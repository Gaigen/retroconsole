#define _POSIX_C_SOURCE 200809L
#include <stdlib.h>
#include <string.h>

#ifdef _WIN32
#include <windows.h>
#define EXPORT __declspec(dllexport)
typedef HMODULE Loader;
typedef CRITICAL_SECTION Mutex;
static Loader open_loader(void) { return LoadLibraryExW(L"vulkan-1.dll", NULL, LOAD_LIBRARY_SEARCH_SYSTEM32); }
static void close_loader(Loader loader) { FreeLibrary(loader); }
static void init_mutex(Mutex *mutex) { InitializeCriticalSection(mutex); }
static void destroy_mutex(Mutex *mutex) { DeleteCriticalSection(mutex); }
static void lock_mutex(Mutex *mutex) { EnterCriticalSection(mutex); }
static void unlock_mutex(Mutex *mutex) { LeaveCriticalSection(mutex); }
#else
#include <dlfcn.h>
#include <pthread.h>
#define EXPORT __attribute__((visibility("default")))
typedef void *Loader;
typedef pthread_mutex_t Mutex;
static Loader open_loader(void) { return dlopen("libvulkan.so.1", RTLD_NOW | RTLD_LOCAL); }
static void close_loader(Loader loader) { dlclose(loader); }
static void init_mutex(Mutex *mutex) {
    pthread_mutexattr_t attributes;
    pthread_mutexattr_init(&attributes);
    pthread_mutexattr_settype(&attributes, PTHREAD_MUTEX_RECURSIVE);
    pthread_mutex_init(mutex, &attributes);
    pthread_mutexattr_destroy(&attributes);
}
static void destroy_mutex(Mutex *mutex) { pthread_mutex_destroy(mutex); }
static void lock_mutex(Mutex *mutex) { pthread_mutex_lock(mutex); }
static void unlock_mutex(Mutex *mutex) { pthread_mutex_unlock(mutex); }
#endif

#define VK_NO_PROTOTYPES
#include "libretro_vulkan.h"

#ifdef _WIN32
#include <vulkan/vulkan_win32.h>
#define OFFSCREEN_SURFACE_EXTENSION VK_KHR_WIN32_SURFACE_EXTENSION_NAME
#else
#define OFFSCREEN_SURFACE_EXTENSION VK_EXT_HEADLESS_SURFACE_EXTENSION_NAME
#endif

static PFN_vkGetInstanceProcAddr loader_entry(Loader loader) {
#ifdef _WIN32
    return (PFN_vkGetInstanceProcAddr)(void *)GetProcAddress(loader, "vkGetInstanceProcAddr");
#else
    return (PFN_vkGetInstanceProcAddr)dlsym(loader, "vkGetInstanceProcAddr");
#endif
}

#define SLOT_COUNT 3
#define MAX_DIMENSION 4096
#define DEVICE_FUNCTIONS(X) \
    X(DestroyDevice) X(GetDeviceQueue) X(DeviceWaitIdle) X(QueueSubmit) \
    X(CreateCommandPool) X(DestroyCommandPool) X(AllocateCommandBuffers) \
    X(ResetCommandBuffer) X(BeginCommandBuffer) X(EndCommandBuffer) \
    X(CreateFence) X(DestroyFence) X(GetFenceStatus) X(WaitForFences) X(ResetFences) \
    X(CreateBuffer) X(DestroyBuffer) X(GetBufferMemoryRequirements) X(AllocateMemory) \
    X(FreeMemory) X(BindBufferMemory) X(MapMemory) X(UnmapMemory) X(InvalidateMappedMemoryRanges) \
    X(CmdPipelineBarrier) X(CmdCopyImageToBuffer)

typedef struct {
    VkCommandBuffer command;
    VkFence fence;
    VkBuffer buffer;
    VkDeviceMemory memory;
    uint32_t *pixels;
    VkDeviceSize capacity;
    bool coherent, pending, bgra, packed10;
    int width, height;
    uint64_t serial;
} Slot;

typedef struct {
    struct retro_hw_render_interface_vulkan api;
    struct retro_hw_render_context_negotiation_interface_vulkan negotiation;
    VkPhysicalDeviceMemoryProperties memory_properties;
    VkSurfaceKHR surface;
#ifdef _WIN32
    HWND window;
#endif
    Loader loader;
    Mutex mutex;
#define DECLARE(name) PFN_vk##name name;
    DEVICE_FUNCTIONS(DECLARE)
#undef DECLARE
    VkCommandPool pool;
    Slot slots[SLOT_COUNT];
    unsigned index;
    uint64_t submitted, presented;
    bool core_resources, needs_surface;
    struct retro_vulkan_image image;
    uint32_t source_family, wait_count, command_count;
    VkSemaphore *wait;
    VkPipelineStageFlags *wait_stages;
    VkSemaphore signal;
    VkCommandBuffer *commands; /* Free entry after the core's commands for our copy. */
    VkResult failure;
} Vulkan;

#define INSTANCE(v, name) ((PFN_vk##name)(v)->api.get_instance_proc_addr((v)->api.instance, "vk" #name))

static void lock_queue(void *handle) { lock_mutex(&((Vulkan *)handle)->mutex); }
static void unlock_queue(void *handle) { unlock_mutex(&((Vulkan *)handle)->mutex); }

static uint32_t sync_index(void *handle) {
    Vulkan *v = handle;
    lock_queue(v);
    unsigned index = v->index;
    unlock_queue(v);
    return index;
}

static uint32_t sync_mask(void *handle) { (void)handle; return (1u << SLOT_COUNT) - 1; }

static VkResult wait_slot(Vulkan *v, Slot *slot) {
    if (!slot->pending) return VK_SUCCESS;
    VkResult result = v->WaitForFences(v->api.device, 1, &slot->fence, VK_TRUE, UINT64_MAX);
    if (result == VK_SUCCESS) slot->pending = false;
    return result;
}

static void wait_sync(void *handle) {
    Vulkan *v = handle;
    lock_queue(v);
    VkResult result = wait_slot(v, &v->slots[v->index]);
    if (result != VK_SUCCESS) v->failure = result;
    unlock_queue(v);
}

static void set_image(void *handle, const struct retro_vulkan_image *image, uint32_t count,
                      const VkSemaphore *semaphores, uint32_t family) {
    Vulkan *v = handle;
    lock_queue(v);
    v->image = image ? *image : (struct retro_vulkan_image){0};
    v->source_family = family;
    v->wait_count = 0;
    if (count) {
        VkSemaphore *wait = realloc(v->wait, (size_t)count * sizeof(*wait));
        VkPipelineStageFlags *stages = realloc(v->wait_stages, (size_t)count * sizeof(*stages));
        if (wait) v->wait = wait;
        if (stages) v->wait_stages = stages;
        if (wait && stages) {
            memcpy(wait, semaphores, (size_t)count * sizeof(*wait));
            for (uint32_t i = 0; i < count; i++) stages[i] = VK_PIPELINE_STAGE_ALL_COMMANDS_BIT;
            v->wait_count = count;
        } else {
            v->failure = VK_ERROR_OUT_OF_HOST_MEMORY;
        }
    }
    unlock_queue(v);
}

static void set_commands(void *handle, uint32_t count, const VkCommandBuffer *commands) {
    Vulkan *v = handle;
    lock_queue(v);
    VkCommandBuffer *copy = realloc(v->commands, ((size_t)count + 1) * sizeof(*copy));
    if (copy) {
        v->commands = copy;
        if (count) memcpy(copy, commands, (size_t)count * sizeof(*copy));
        v->command_count = count;
    } else {
        v->failure = VK_ERROR_OUT_OF_HOST_MEMORY;
    }
    unlock_queue(v);
}

static void set_signal(void *handle, VkSemaphore semaphore) {
    Vulkan *v = handle;
    lock_queue(v);
    v->signal = semaphore;
    unlock_queue(v);
}

EXPORT int rcv_available(void) {
    Loader loader = open_loader();
    if (!loader) return 0;
    bool available = loader_entry(loader) != NULL;
    close_loader(loader);
    return available;
}

EXPORT Vulkan *rcv_create(void) {
    Vulkan *v = calloc(1, sizeof(*v));
    if (!v) return NULL;
    init_mutex(&v->mutex);
    v->api.interface_version = RETRO_HW_RENDER_INTERFACE_VULKAN_VERSION;
    v->api.interface_type = RETRO_HW_RENDER_INTERFACE_VULKAN;
    v->api.handle = v;
    v->api.set_image = set_image;
    v->api.get_sync_index = sync_index;
    v->api.get_sync_index_mask = sync_mask;
    v->api.set_command_buffers = set_commands;
    v->api.wait_sync_index = wait_sync;
    v->api.lock_queue = lock_queue;
    v->api.unlock_queue = unlock_queue;
    v->api.set_signal_semaphore = set_signal;
    v->index = SLOT_COUNT - 1;
    return v;
}

EXPORT int rcv_negotiate(Vulkan *v, const struct retro_hw_render_context_negotiation_interface_vulkan *candidate) {
    if (v->api.instance || !candidate ||
        candidate->interface_type != RETRO_HW_RENDER_CONTEXT_NEGOTIATION_INTERFACE_VULKAN ||
        !candidate->interface_version) return 0;
    v->negotiation = (struct retro_hw_render_context_negotiation_interface_vulkan){
        .interface_type = candidate->interface_type, .interface_version = candidate->interface_version,
        .get_application_info = candidate->get_application_info,
        .create_device = candidate->create_device, .destroy_device = candidate->destroy_device
    };
    if (candidate->interface_version >= 2 && candidate->get_application_info) {
        v->negotiation.create_instance = candidate->create_instance;
        v->negotiation.create_device2 = candidate->create_device2;
    }
    return 1;
}

static bool has_extension(const char *const *extensions, uint32_t count, const char *name) {
    for (uint32_t i = 0; i < count; i++) {
        if (strcmp(extensions[i], name) == 0) return true;
    }
    return false;
}

static VkInstance create_instance(void *handle, const VkInstanceCreateInfo *info) {
    Vulkan *v = handle;
    VkInstance instance = VK_NULL_HANDLE;
    VkInstanceCreateInfo headless = *info;
    // Some cores resolve surface entry points even when the frontend passes no surface.
    PFN_vkEnumerateInstanceExtensionProperties enumerate = INSTANCE(v, EnumerateInstanceExtensionProperties);
    uint32_t count = 0;
    VkExtensionProperties *available = NULL;
    if (enumerate(NULL, &count, NULL) == VK_SUCCESS && count) available = calloc(count, sizeof(*available));
    if (!available || enumerate(NULL, &count, available) != VK_SUCCESS) count = 0;
    const char **extensions = calloc((size_t)info->enabledExtensionCount + 2, sizeof(*extensions));
    if (!extensions) {
        free(available);
        return VK_NULL_HANDLE;
    }
    for (uint32_t i = 0; i < info->enabledExtensionCount; i++) extensions[i] = info->ppEnabledExtensionNames[i];
    unsigned extra_count = v->needs_surface ? 2 : 1;
    const char *extra[] = {VK_KHR_SURFACE_EXTENSION_NAME, OFFSCREEN_SURFACE_EXTENSION};
    for (unsigned i = 0; i < extra_count; i++) {
        if (has_extension(extensions, headless.enabledExtensionCount, extra[i])) continue;
        for (uint32_t j = 0; j < count; j++) {
            if (strcmp(available[j].extensionName, extra[i]) == 0) {
                extensions[headless.enabledExtensionCount++] = extra[i];
                break;
            }
        }
    }
    free(available);
    headless.ppEnabledExtensionNames = extensions;
    VkResult result = INSTANCE(v, CreateInstance)(&headless, NULL, &instance);
    free(extensions);
    return result == VK_SUCCESS ? instance : VK_NULL_HANDLE;
}

static bool create_surface(Vulkan *v) {
#ifdef _WIN32
    PFN_vkCreateWin32SurfaceKHR create = INSTANCE(v, CreateWin32SurfaceKHR);
    if (!create) return false;
    HINSTANCE module = GetModuleHandleW(NULL);
    v->window = CreateWindowExW(0, L"STATIC", L"", WS_POPUP, 0, 0, 1, 1, NULL, NULL, module, NULL);
    if (!v->window) return false;
    const VkWin32SurfaceCreateInfoKHR info = {
        .sType = VK_STRUCTURE_TYPE_WIN32_SURFACE_CREATE_INFO_KHR, .hinstance = module, .hwnd = v->window
    };
#else
    PFN_vkCreateHeadlessSurfaceEXT create = INSTANCE(v, CreateHeadlessSurfaceEXT);
    if (!create) return false;
    const VkHeadlessSurfaceCreateInfoEXT info = {.sType = VK_STRUCTURE_TYPE_HEADLESS_SURFACE_CREATE_INFO_EXT};
#endif
    return create(v->api.instance, &info, NULL, &v->surface) == VK_SUCCESS;
}

static VkDevice create_device(VkPhysicalDevice gpu, void *handle, const VkDeviceCreateInfo *info) {
    Vulkan *v = handle;
    VkDevice device = VK_NULL_HANDLE;
    return INSTANCE(v, CreateDevice)(gpu, info, NULL, &device) == VK_SUCCESS ? device : VK_NULL_HANDLE;
}

static bool default_device(Vulkan *v, struct retro_vulkan_context *context) {
    PFN_vkEnumeratePhysicalDevices enumerate = INSTANCE(v, EnumeratePhysicalDevices);
    PFN_vkGetPhysicalDeviceQueueFamilyProperties queues = INSTANCE(v, GetPhysicalDeviceQueueFamilyProperties);
    PFN_vkGetPhysicalDeviceProperties properties = INSTANCE(v, GetPhysicalDeviceProperties);
    uint32_t count = 0;
    if (enumerate(v->api.instance, &count, NULL) != VK_SUCCESS || !count) return false;
    VkPhysicalDevice *devices = calloc(count, sizeof(*devices));
    if (!devices) return false;
    int best_score = 0;
    if (enumerate(v->api.instance, &count, devices) == VK_SUCCESS) {
        for (uint32_t i = 0; i < count; i++) {
            VkPhysicalDeviceProperties info;
            properties(devices[i], &info);
            int score = info.deviceType == VK_PHYSICAL_DEVICE_TYPE_DISCRETE_GPU ? 3 :
                        info.deviceType == VK_PHYSICAL_DEVICE_TYPE_INTEGRATED_GPU ? 2 : 1;
            if (score <= best_score) continue;
            uint32_t families = 0;
            queues(devices[i], &families, NULL);
            VkQueueFamilyProperties *props = calloc(families, sizeof(*props));
            if (!props) continue;
            queues(devices[i], &families, props);
            for (uint32_t f = 0; f < families; f++) {
                const VkQueueFlags required = VK_QUEUE_GRAPHICS_BIT | VK_QUEUE_COMPUTE_BIT;
                if (props[f].queueCount && (props[f].queueFlags & required) == required) {
                    context->gpu = devices[i];
                    context->queue_family_index = f;
                    best_score = score;
                    break;
                }
            }
            free(props);
        }
    }
    free(devices);
    if (!context->gpu) return false;
    const float priority = 1.0f;
    const VkDeviceQueueCreateInfo queue = {
        .sType = VK_STRUCTURE_TYPE_DEVICE_QUEUE_CREATE_INFO, .queueFamilyIndex = context->queue_family_index,
        .queueCount = 1, .pQueuePriorities = &priority
    };
    const VkDeviceCreateInfo info = {
        .sType = VK_STRUCTURE_TYPE_DEVICE_CREATE_INFO, .queueCreateInfoCount = 1, .pQueueCreateInfos = &queue
    };
    context->device = create_device(context->gpu, v, &info);
    return context->device != VK_NULL_HANDLE;
}

EXPORT int rcv_open(Vulkan *v) {
    if (v->api.instance || v->loader) return 0;
    v->loader = open_loader();
    if (!v->loader) return 0;
    v->api.get_instance_proc_addr = loader_entry(v->loader);
    if (!v->api.get_instance_proc_addr) return 0;
    const VkApplicationInfo fallback = {
        .sType = VK_STRUCTURE_TYPE_APPLICATION_INFO, .pApplicationName = "RetroConsole",
        .apiVersion = VK_API_VERSION_1_0
    };
    const VkApplicationInfo *app = v->negotiation.get_application_info ? v->negotiation.get_application_info() : NULL;
    if (!app) app = &fallback;
    // Dolphin gates its libretro swapchain on the surface supplied by the frontend.
    v->needs_surface = app->pApplicationName && strcmp(app->pApplicationName, "Dolphin-Emu") == 0;
    if (v->negotiation.create_instance) {
        v->api.instance = v->negotiation.create_instance(v->api.get_instance_proc_addr, app, create_instance, v);
        v->core_resources = v->api.instance != VK_NULL_HANDLE;
    } else {
        const VkInstanceCreateInfo info = {.sType = VK_STRUCTURE_TYPE_INSTANCE_CREATE_INFO, .pApplicationInfo = app};
        v->api.instance = create_instance(v, &info);
    }
    if (!v->api.instance) return 0;
    if (v->needs_surface && !create_surface(v)) return 0;

    struct retro_vulkan_context context = {0};
    bool created = false;
    if (v->negotiation.create_device2) {
        created = v->negotiation.create_device2(&context, v->api.instance, VK_NULL_HANDLE, v->surface,
                                                v->api.get_instance_proc_addr, create_device, v);
    } else if (v->negotiation.create_device) {
        const VkPhysicalDeviceFeatures features = {0};
        created = v->negotiation.create_device(&context, v->api.instance, VK_NULL_HANDLE, v->surface,
                                               v->api.get_instance_proc_addr, NULL, 0, NULL, 0, &features);
    }
    if (created) v->core_resources = true;
    else {
        memset(&context, 0, sizeof(context));
        if (!default_device(v, &context)) return 0;
    }
    v->api.device = context.device;
    v->api.gpu = context.gpu;
    v->api.queue = context.queue;
    v->api.queue_index = context.queue_family_index;
    v->api.get_device_proc_addr = INSTANCE(v, GetDeviceProcAddr);
#define LOAD(name) v->name = (PFN_vk##name)v->api.get_device_proc_addr(v->api.device, "vk" #name);
    DEVICE_FUNCTIONS(LOAD)
#undef LOAD
    if (!v->api.queue) v->GetDeviceQueue(v->api.device, v->api.queue_index, 0, &v->api.queue);
    INSTANCE(v, GetPhysicalDeviceMemoryProperties)(v->api.gpu, &v->memory_properties);
    const VkCommandPoolCreateInfo pool = {
        .sType = VK_STRUCTURE_TYPE_COMMAND_POOL_CREATE_INFO, .flags = VK_COMMAND_POOL_CREATE_RESET_COMMAND_BUFFER_BIT,
        .queueFamilyIndex = v->api.queue_index
    };
    if (v->CreateCommandPool(v->api.device, &pool, NULL, &v->pool) != VK_SUCCESS) return 0;
    VkCommandBuffer commands[SLOT_COUNT];
    const VkCommandBufferAllocateInfo allocation = {
        .sType = VK_STRUCTURE_TYPE_COMMAND_BUFFER_ALLOCATE_INFO, .commandPool = v->pool,
        .level = VK_COMMAND_BUFFER_LEVEL_PRIMARY, .commandBufferCount = SLOT_COUNT
    };
    if (v->AllocateCommandBuffers(v->api.device, &allocation, commands) != VK_SUCCESS) return 0;
    const VkFenceCreateInfo fence = {.sType = VK_STRUCTURE_TYPE_FENCE_CREATE_INFO};
    for (unsigned i = 0; i < SLOT_COUNT; i++) {
        v->slots[i].command = commands[i];
        if (v->CreateFence(v->api.device, &fence, NULL, &v->slots[i].fence) != VK_SUCCESS) return 0;
    }
    return 1;
}

EXPORT const struct retro_hw_render_interface_vulkan *rcv_interface(Vulkan *v) { return &v->api; }

static void free_buffer(Vulkan *v, Slot *slot) {
    if (slot->pixels) v->UnmapMemory(v->api.device, slot->memory);
    if (slot->buffer) v->DestroyBuffer(v->api.device, slot->buffer, NULL);
    if (slot->memory) v->FreeMemory(v->api.device, slot->memory, NULL);
    slot->pixels = NULL;
    slot->buffer = VK_NULL_HANDLE;
    slot->memory = VK_NULL_HANDLE;
    slot->capacity = 0;
}

static VkResult prepare_buffer(Vulkan *v, Slot *slot, VkDeviceSize size) {
    if (slot->capacity >= size) return VK_SUCCESS;
    free_buffer(v, slot);
    const VkBufferCreateInfo info = {
        .sType = VK_STRUCTURE_TYPE_BUFFER_CREATE_INFO, .size = size, .usage = VK_BUFFER_USAGE_TRANSFER_DST_BIT,
        .sharingMode = VK_SHARING_MODE_EXCLUSIVE
    };
    VkResult result = v->CreateBuffer(v->api.device, &info, NULL, &slot->buffer);
    if (result != VK_SUCCESS) return result;
    VkMemoryRequirements requirements;
    v->GetBufferMemoryRequirements(v->api.device, slot->buffer, &requirements);
    int score = 0;
    uint32_t selected = 0;
    for (uint32_t i = 0; i < v->memory_properties.memoryTypeCount; i++) {
        VkMemoryPropertyFlags flags = v->memory_properties.memoryTypes[i].propertyFlags;
        if (!(requirements.memoryTypeBits & (1u << i)) || !(flags & VK_MEMORY_PROPERTY_HOST_VISIBLE_BIT)) continue;
        int rank = 1 + (flags & VK_MEMORY_PROPERTY_HOST_CACHED_BIT ? 2 : 0)
                     + (flags & VK_MEMORY_PROPERTY_HOST_COHERENT_BIT ? 1 : 0);
        if (rank > score) {
            score = rank;
            selected = i;
        }
    }
    if (!score) return VK_ERROR_FEATURE_NOT_PRESENT;
    const VkMemoryAllocateInfo allocation = {
        .sType = VK_STRUCTURE_TYPE_MEMORY_ALLOCATE_INFO, .allocationSize = requirements.size,
        .memoryTypeIndex = selected
    };
    result = v->AllocateMemory(v->api.device, &allocation, NULL, &slot->memory);
    if (result == VK_SUCCESS) result = v->BindBufferMemory(v->api.device, slot->buffer, slot->memory, 0);
    if (result == VK_SUCCESS) result = v->MapMemory(v->api.device, slot->memory, 0, VK_WHOLE_SIZE, 0,
                                                    (void **)&slot->pixels);
    if (result == VK_SUCCESS) slot->capacity = size;
    slot->coherent = (v->memory_properties.memoryTypes[selected].propertyFlags & VK_MEMORY_PROPERTY_HOST_COHERENT_BIT) != 0;
    return result;
}

static VkResult record_copy(Vulkan *v, Slot *slot, int width, int height, bool copy, bool ownership) {
    VkCommandBuffer command = slot->command;
    VkResult result = v->ResetCommandBuffer(command, 0);
    if (result != VK_SUCCESS) return result;
    const VkCommandBufferBeginInfo begin = {
        .sType = VK_STRUCTURE_TYPE_COMMAND_BUFFER_BEGIN_INFO, .flags = VK_COMMAND_BUFFER_USAGE_ONE_TIME_SUBMIT_BIT
    };
    result = v->BeginCommandBuffer(command, &begin);
    if (result != VK_SUCCESS) return result;
    const VkImageViewCreateInfo *view = &v->image.create_info;
    VkImageLayout layout = v->image.image_layout;
    VkImageLayout transfer = layout == VK_IMAGE_LAYOUT_GENERAL ? layout : VK_IMAGE_LAYOUT_TRANSFER_SRC_OPTIMAL;
    VkImageMemoryBarrier barrier = {
        .sType = VK_STRUCTURE_TYPE_IMAGE_MEMORY_BARRIER,
        .oldLayout = layout, .newLayout = layout,
        .srcQueueFamilyIndex = v->source_family, .dstQueueFamilyIndex = v->api.queue_index,
        .image = view->image, .subresourceRange = view->subresourceRange
    };
    if (ownership) {
        barrier.dstAccessMask = VK_ACCESS_MEMORY_READ_BIT | VK_ACCESS_MEMORY_WRITE_BIT;
        v->CmdPipelineBarrier(command, VK_PIPELINE_STAGE_TOP_OF_PIPE_BIT, VK_PIPELINE_STAGE_ALL_COMMANDS_BIT,
                              0, 0, NULL, 0, NULL, 1, &barrier);
    }
    if (copy) {
        barrier.srcAccessMask = VK_ACCESS_MEMORY_READ_BIT | VK_ACCESS_MEMORY_WRITE_BIT;
        barrier.dstAccessMask = VK_ACCESS_TRANSFER_READ_BIT;
        barrier.newLayout = transfer;
        barrier.srcQueueFamilyIndex = VK_QUEUE_FAMILY_IGNORED;
        barrier.dstQueueFamilyIndex = VK_QUEUE_FAMILY_IGNORED;
        v->CmdPipelineBarrier(command, VK_PIPELINE_STAGE_ALL_COMMANDS_BIT, VK_PIPELINE_STAGE_TRANSFER_BIT,
                              0, 0, NULL, 0, NULL, 1, &barrier);
        const VkBufferImageCopy region = {
            .imageSubresource = { VK_IMAGE_ASPECT_COLOR_BIT, view->subresourceRange.baseMipLevel,
                                  view->subresourceRange.baseArrayLayer, 1 },
            .imageExtent = {(uint32_t)width, (uint32_t)height, 1}
        };
        v->CmdCopyImageToBuffer(command, view->image, transfer, slot->buffer, 1, &region);
        const VkBufferMemoryBarrier host = {
            .sType = VK_STRUCTURE_TYPE_BUFFER_MEMORY_BARRIER, .srcAccessMask = VK_ACCESS_TRANSFER_WRITE_BIT,
            .dstAccessMask = VK_ACCESS_HOST_READ_BIT, .srcQueueFamilyIndex = VK_QUEUE_FAMILY_IGNORED,
            .dstQueueFamilyIndex = VK_QUEUE_FAMILY_IGNORED, .buffer = slot->buffer, .size = VK_WHOLE_SIZE
        };
        barrier.srcAccessMask = VK_ACCESS_TRANSFER_READ_BIT;
        barrier.dstAccessMask = VK_ACCESS_MEMORY_READ_BIT | VK_ACCESS_MEMORY_WRITE_BIT;
        barrier.oldLayout = transfer;
        barrier.newLayout = layout;
        v->CmdPipelineBarrier(command, VK_PIPELINE_STAGE_TRANSFER_BIT,
                              VK_PIPELINE_STAGE_ALL_COMMANDS_BIT | VK_PIPELINE_STAGE_HOST_BIT,
                              0, 0, NULL, 1, &host, 1, &barrier);
    }
    if (ownership) {
        barrier.oldLayout = layout;
        barrier.newLayout = layout;
        barrier.srcAccessMask = VK_ACCESS_MEMORY_READ_BIT | VK_ACCESS_MEMORY_WRITE_BIT;
        barrier.dstAccessMask = 0;
        barrier.srcQueueFamilyIndex = v->api.queue_index;
        barrier.dstQueueFamilyIndex = v->source_family;
        v->CmdPipelineBarrier(command, VK_PIPELINE_STAGE_ALL_COMMANDS_BIT, VK_PIPELINE_STAGE_BOTTOM_OF_PIPE_BIT,
                              0, 0, NULL, 0, NULL, 1, &barrier);
    }
    return v->EndCommandBuffer(command);
}

EXPORT void rcv_begin(Vulkan *v) {
    lock_queue(v);
    v->index = (v->index + 1) % SLOT_COUNT;
    unlock_queue(v);
    wait_sync(v);
}

EXPORT int rcv_finish(Vulkan *v, int width, int height, int capture) {
    lock_queue(v);
    Slot *slot = &v->slots[v->index];
    bool image = width > 0 && height > 0 && v->image.create_info.image;
    VkFormat format = v->image.create_info.format;
    bool packed10 = format == VK_FORMAT_A2B10G10R10_UNORM_PACK32 || format == VK_FORMAT_A2R10G10B10_UNORM_PACK32;
    bool bgra = format == VK_FORMAT_B8G8R8A8_UNORM || format == VK_FORMAT_B8G8R8A8_SRGB ||
                format == VK_FORMAT_A2R10G10B10_UNORM_PACK32;
    bool rgba = format == VK_FORMAT_R8G8B8A8_UNORM || format == VK_FORMAT_R8G8B8A8_SRGB ||
                format == VK_FORMAT_A8B8G8R8_UNORM_PACK32 || format == VK_FORMAT_A8B8G8R8_SRGB_PACK32;
    bool copy = capture && image && width <= MAX_DIMENSION && height <= MAX_DIMENSION && (bgra || rgba || packed10);
    bool unsupported = capture && image && !copy;
    uint32_t waits = image && !v->command_count ? v->wait_count : 0;
    bool ownership = waits && v->source_family != VK_QUEUE_FAMILY_IGNORED && v->source_family != v->api.queue_index;
    VkResult result = v->failure;
    if (result == VK_SUCCESS && copy) {
        slot->serial = 0;
        result = prepare_buffer(v, slot, (VkDeviceSize)width * height * 4);
    }
    if (result == VK_SUCCESS && (copy || ownership)) result = record_copy(v, slot, width, height, copy, ownership);

    if (result == VK_SUCCESS && (copy || ownership || waits || v->command_count || v->signal)) {
        uint32_t count = v->command_count;
        const VkCommandBuffer *commands = v->commands;
        if (copy || ownership) {
            if (count) {
                v->commands[count++] = slot->command;
            } else {
                commands = &slot->command;
                count = 1;
            }
        }
        const VkSubmitInfo submit = {
            .sType = VK_STRUCTURE_TYPE_SUBMIT_INFO,
            .waitSemaphoreCount = waits, .pWaitSemaphores = v->wait, .pWaitDstStageMask = v->wait_stages,
            .commandBufferCount = count, .pCommandBuffers = commands,
            .signalSemaphoreCount = v->signal ? 1 : 0, .pSignalSemaphores = &v->signal
        };
        result = v->ResetFences(v->api.device, 1, &slot->fence);
        if (result == VK_SUCCESS) result = v->QueueSubmit(v->api.queue, 1, &submit, slot->fence);
        if (result == VK_SUCCESS) {
            slot->pending = true;
            if (copy) {
                slot->serial = ++v->submitted;
                slot->width = width;
                slot->height = height;
                slot->bgra = bgra;
                slot->packed10 = packed10;
            }
        }
    }
    v->wait_count = 0;
    v->command_count = 0;
    v->signal = VK_NULL_HANDLE;
    v->image.create_info.image = VK_NULL_HANDLE;
    v->failure = result;
    unlock_queue(v);
    return result != VK_SUCCESS ? result : unsupported ? VK_ERROR_FORMAT_NOT_SUPPORTED : VK_SUCCESS;
}

/* Return the latest completed frame. Report geometry without consuming it if the caller needs more room. */
EXPORT int rcv_take(Vulkan *v, uint32_t *output, int capacity, int *dimensions) {
    lock_queue(v);
    Slot *latest = NULL;
    for (unsigned i = 0; i < SLOT_COUNT; i++) {
        Slot *slot = &v->slots[i];
        if (slot->serial <= v->presented || (latest && slot->serial <= latest->serial)) continue;
        if (slot->pending && v->GetFenceStatus(v->api.device, slot->fence) != VK_SUCCESS) continue;
        latest = slot;
    }
    if (!latest) {
        unlock_queue(v);
        return 0;
    }
    dimensions[0] = latest->width;
    dimensions[1] = latest->height;
    if (!output || capacity < latest->width * latest->height) {
        unlock_queue(v);
        return -1;
    }
    if (!latest->coherent) {
        const VkMappedMemoryRange range = {
            .sType = VK_STRUCTURE_TYPE_MAPPED_MEMORY_RANGE, .memory = latest->memory, .size = VK_WHOLE_SIZE
        };
        if (v->InvalidateMappedMemoryRanges(v->api.device, 1, &range) != VK_SUCCESS) {
            unlock_queue(v);
            return 0;
        }
    }
    for (int y = 0; y < latest->height; y++) {
        const uint32_t *pixels = latest->pixels + y * latest->width;
        uint32_t *target = output + y * latest->width;
        if (latest->packed10) {
            unsigned red_shift = latest->bgra ? 22 : 2;
            unsigned blue_shift = latest->bgra ? 2 : 22;
            for (int x = 0; x < latest->width; x++) {
                uint32_t pixel = pixels[x];
                uint32_t red = (pixel >> red_shift) & 0xffu;
                uint32_t green = (pixel >> 12) & 0xffu;
                uint32_t blue = (pixel >> blue_shift) & 0xffu;
                target[x] = 0xff000000u | (red << 16) | (green << 8) | blue;
            }
        } else if (latest->bgra) {
            for (int x = 0; x < latest->width; x++) target[x] = pixels[x] | 0xff000000u;
        } else {
            for (int x = 0; x < latest->width; x++) {
                uint32_t pixel = pixels[x];
                target[x] = 0xff000000u | ((pixel & 0xffu) << 16) | (pixel & 0xff00u) | ((pixel >> 16) & 0xffu);
            }
        }
    }
    v->presented = latest->serial;
    unlock_queue(v);
    return 1;
}

EXPORT void rcv_idle(Vulkan *v) {
    lock_queue(v);
    if (v->api.device) v->DeviceWaitIdle(v->api.device);
    unlock_queue(v);
}

EXPORT void rcv_free(Vulkan *v) {
    if (!v) return;
    if (v->api.device) {
        rcv_idle(v);
        for (unsigned i = 0; i < SLOT_COUNT; i++) {
            Slot *slot = &v->slots[i];
            free_buffer(v, slot);
            if (slot->fence) v->DestroyFence(v->api.device, slot->fence, NULL);
        }
        if (v->pool) v->DestroyCommandPool(v->api.device, v->pool, NULL);
    }
    if (v->core_resources && v->negotiation.destroy_device) v->negotiation.destroy_device();
    if (v->api.device) v->DestroyDevice(v->api.device, NULL);
    if (v->surface) INSTANCE(v, DestroySurfaceKHR)(v->api.instance, v->surface, NULL);
    if (v->api.instance) INSTANCE(v, DestroyInstance)(v->api.instance, NULL);
#ifdef _WIN32
    if (v->window) DestroyWindow(v->window);
#endif
    if (v->loader) close_loader(v->loader);
    free(v->wait);
    free(v->wait_stages);
    free(v->commands);
    destroy_mutex(&v->mutex);
    free(v);
}
