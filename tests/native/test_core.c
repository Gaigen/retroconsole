/* Synthetic libretro ABI fixture, not an emulator or game. No ROM/BIOS required. */
#include <stdint.h>
#include <stddef.h>
#include <stdbool.h>
#include <string.h>
typedef bool (*environment_t)(unsigned,void*);
typedef void (*video_t)(const void*,unsigned,unsigned,size_t);
typedef size_t (*audio_t)(const int16_t*,size_t);
typedef void (*poll_t)(void);
typedef int16_t (*input_t)(unsigned,unsigned,unsigned,unsigned);
static environment_t environment;
static video_t video;
static audio_t audio;
static poll_t poll;
static input_t input;
static uint32_t ticks;
static uint8_t ram[65];
static bool blue_at_init;
struct system_info {const char *name,*version,*extensions;bool fullpath,block_extract;};
struct game_info {const char *path;const void *data;size_t size;const char *meta;};
struct geometry {unsigned width,height,max_width,max_height;float aspect;};
struct av_info {struct geometry geometry;double fps,rate;};
struct core_variable {
    const char *key;
    const char *value;
};
struct core_option_value {
    const char *value;
    const char *label;
};
struct core_option_v2 {
    const char *key;
    const char *description;
    const char *categorized_description;
    const char *info;
    const char *categorized_info;
    const char *category;
    struct core_option_value values[128];
    const char *default_value;
};
struct core_options_v2 {
    const void *categories;
    const struct core_option_v2 *definitions;
};
struct core_options_v2_intl {
    const struct core_options_v2 *us;
    const struct core_options_v2 *local;
};
struct controller_description {
    const char *description;
    unsigned id;
};
struct controller_info {
    const struct controller_description *types;
    unsigned count;
};
static const struct controller_description fixture_port_one[] = {
    {"Joypad", 1},
    {"Fixture Analog Pad", 257}
};
static const struct controller_description fixture_port_two[] = {
    {"Joypad", 1},
    {"Fixture Second Pad", 513}
};
static const struct controller_info fixture_ports[] = {
    {fixture_port_one, 2},
    {fixture_port_two, 2},
    {NULL, 0}
};
static const struct controller_info fixture_four_ports[] = {
    {fixture_port_one, 2},
    {fixture_port_two, 2},
    {fixture_port_one, 2},
    {fixture_port_two, 2},
    {NULL, 0}
};
static const struct core_variable fixture_variables[] = {
    {"fixture_color", "Frame color; red|blue|green"},
    {NULL, NULL}
};
static const struct core_option_v2 fixture_definitions[] = {
    {
        .key = "fixture_scale",
        .description = "Frame scale",
        .info = "Choose the scale of the test picture.",
        .category = "video",
        .values = {{"1x", NULL}, {"2x", NULL}},
        .default_value = "1x"
    },
    {
        .key = "fixture_internal_resolution",
        .description = "Graphics > Internal Resolution",
        .values = {{"native", "Original Size"}, {"2x", "Double Size"}},
        .default_value = "native"
    },
    {
        .key = "fixture_latency",
        .description = "Latency",
        .category = "audio",
        .values = {{"low", NULL}, {"high", NULL}},
        .default_value = "low"
    },
    {0}
};
static const struct core_options_v2 fixture_options = {NULL, fixture_definitions};
static const struct core_options_v2_intl fixture_international = {&fixture_options, NULL};

static bool option_is(const char *key, const char *expected) {
    struct core_variable variable = {key, NULL};
    return environment(15, &variable) && variable.value && strcmp(variable.value, expected) == 0;
}
unsigned retro_api_version(void){return 1;}
void retro_set_environment(environment_t cb){environment=cb;}
void retro_set_video_refresh(video_t cb){video=cb;}
void retro_set_audio_sample(void *cb){(void)cb;}
void retro_set_audio_sample_batch(audio_t cb){audio=cb;}
void retro_set_input_poll(poll_t cb){poll=cb;}
void retro_set_input_state(input_t cb){input=cb;}
void retro_init(void){
    int format = 1;
    environment(10, &format);
    environment(16, (void *)fixture_variables);
    environment(68, (void *)&fixture_international);
    blue_at_init = option_is("fixture_color", "blue");
}
void retro_deinit(void){}
void retro_get_system_info(struct system_info *info){memset(info,0,sizeof(*info));info->name="BackportFixture";info->version="1";info->extensions="bin";}
void retro_get_system_av_info(struct av_info *info){memset(info,0,sizeof(*info));info->geometry=(struct geometry){2,2,2,2,1.0f};info->fps=60;info->rate=48000;}
bool retro_load_game(const void *game){
    const struct game_info *info = game;
    ticks = 0;
    memset(ram, 0, sizeof(ram));
    bool four_ports = info && info->data && info->size && ((const uint8_t *)info->data)[0] == 4;
    environment(35, (void *)(four_ports ? fixture_four_ports : fixture_ports));
    ram[2] = option_is("fixture_color", "red")
            + 2 * option_is("fixture_color", "blue")
            + 3 * option_is("fixture_color", "green");
    ram[3] = option_is("fixture_scale", "2x") ? 2 : option_is("fixture_scale", "1x");
    ram[4] = option_is("fixture_unknown", "enabled");
    ram[7] = blue_at_init;
    return true;
}
void retro_unload_game(void){}
void retro_set_controller_port_device(unsigned port, unsigned device){
    if (port < 4) {
        uint32_t device_id = device;
        unsigned offset = port < 2 ? 8 + port * sizeof(device_id) : 34 + (port - 2) * sizeof(device_id);
        memcpy(ram + offset, &device_id, sizeof(device_id));
    }
}
void retro_run(void){
 uint32_t pixels[4]={0x00112233,0x00aabbcc,0x00000000,0x00ffffff};
 int16_t samples[32];for(int i=0;i<32;i++)samples[i]=(int16_t)(1000+i);
 poll();ram[0]=(uint8_t)(input(0,1,0,0)!=0);ram[6]=(uint8_t)(input(0,1,0,16)!=0);ticks++;
 for (unsigned port = 0; port < 2; port++) {
    int16_t left = input(port, 5, 2, 10);
    int16_t right = input(port, 5, 2, 13);
    uint16_t buttons = (uint16_t)input(port, 1, 0, 256);
    memcpy(ram + 16 + port * 4, &left, sizeof(left));
    memcpy(ram + 18 + port * 4, &right, sizeof(right));
    memcpy(ram + 24 + port * 2, &buttons, sizeof(buttons));
    ram[28 + port] = (uint8_t)input(port, 1, 0, 12);
 }
 int16_t left_x = input(0, 5, 0, 0);
 int16_t right_y = input(0, 5, 1, 1);
 memcpy(ram + 30, &left_x, sizeof(left_x));
 memcpy(ram + 32, &right_y, sizeof(right_y));
 for (unsigned port = 2; port < 4; port++) {
    int16_t state[] = {
        input(port, 1, 0, 256), input(port, 5, 0, 0), input(port, 5, 1, 1),
        input(port, 5, 2, 10), input(port, 5, 2, 13)
    };
    memcpy(ram + 42 + (port - 2) * sizeof(state), state, sizeof(state));
 }
 ram[62] = (uint8_t)input(0, 3, 0, 'a');
 ram[63] = (uint8_t)input(0, 2, 0, 2);
 ram[64] = (uint8_t)input(0, 6, 0, 2);
 video(pixels,2,2,8);audio(samples,16);
}
void retro_reset(void){ticks=0;}
size_t retro_serialize_size(void){return sizeof(ticks);}
bool retro_serialize(void *data,size_t size){if(size!=sizeof(ticks))return false;memcpy(data,&ticks,size);return true;}
bool retro_unserialize(const void *data,size_t size){if(size!=sizeof(ticks))return false;memcpy(&ticks,data,size);return true;}
void *retro_get_memory_data(unsigned id){return id==0?ram:NULL;}
size_t retro_get_memory_size(unsigned id){return id==0?sizeof(ram):0;}
unsigned retro_get_region(void){return 0;}
void retro_cheat_reset(void){}
void retro_cheat_set(unsigned index,bool enabled,const char*code){(void)index;(void)enabled;(void)code;}
