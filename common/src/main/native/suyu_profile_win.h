#ifndef RETROCONSOLE_SUYU_PROFILE_WIN_H
#define RETROCONSOLE_SUYU_PROFILE_WIN_H

#include "pe_import_win.h"

/* Suyu discovers its portable user folder next to the executable. Apply
 * that lookup to the chosen profile directory only inside its core module. */
struct suyu_profile {
    HMODULE module;
    wchar_t executable[MAX_PATH];
    struct suyu_profile *next;
};

static SRWLOCK suyu_profiles_lock = SRWLOCK_INIT;
static struct suyu_profile *suyu_profiles;

static DWORD WINAPI suyu_get_module_file_name(HMODULE module, LPWSTR path, DWORD size)
{
    if (module || !size) return GetModuleFileNameW(module, path, size);

#if defined(__GNUC__) || defined(__clang__)
    void *return_address = __builtin_return_address(0);
#else
    void *return_address = _ReturnAddress();
#endif
    HMODULE caller = NULL;
    GetModuleHandleExA(GET_MODULE_HANDLE_EX_FLAG_FROM_ADDRESS | GET_MODULE_HANDLE_EX_FLAG_UNCHANGED_REFCOUNT,
                      (LPCSTR)return_address, &caller);

    AcquireSRWLockShared(&suyu_profiles_lock);
    const struct suyu_profile *profile = suyu_profiles;
    while (profile && profile->module != caller) profile = profile->next;
    if (!profile) {
        ReleaseSRWLockShared(&suyu_profiles_lock);
        return GetModuleFileNameW(NULL, path, size);
    }
    DWORD length = (DWORD)wcslen(profile->executable);
    if (length < size) {
        memcpy(path, profile->executable, (length + 1) * sizeof(wchar_t));
    } else {
        memcpy(path, profile->executable, (size - 1) * sizeof(wchar_t));
        path[size - 1] = L'\0';
        SetLastError(ERROR_INSUFFICIENT_BUFFER);
        length = size;
    }
    ReleaseSRWLockShared(&suyu_profiles_lock);
    return length;
}

__declspec(dllexport) int hlg_use_suyu_portable_profile(LPCWSTR module_path, LPCWSTR executable)
{
    HMODULE module = GetModuleHandleW(module_path);
    if (!module || wcslen(executable) >= MAX_PATH) return 0;

    AcquireSRWLockExclusive(&suyu_profiles_lock);
    for (struct suyu_profile *profile = suyu_profiles; profile; profile = profile->next) {
        if (profile->module == module) {
            int matches = wcscmp(profile->executable, executable) == 0;
            ReleaseSRWLockExclusive(&suyu_profiles_lock);
            return matches;
        }
    }

    struct suyu_profile *profile = malloc(sizeof(*profile));
    if (!profile) {
        ReleaseSRWLockExclusive(&suyu_profiles_lock);
        return 0;
    }
    if (hlg_replace_import(module, "GetModuleFileNameW", (void *)suyu_get_module_file_name) <= 0) {
        free(profile);
        ReleaseSRWLockExclusive(&suyu_profiles_lock);
        return 0;
    }
    profile->module = module;
    wcscpy(profile->executable, executable);
    profile->next = suyu_profiles;
    suyu_profiles = profile;
    ReleaseSRWLockExclusive(&suyu_profiles_lock);
    return 1;
}

#endif
