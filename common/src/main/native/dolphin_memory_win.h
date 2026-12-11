#ifndef RETROCONSOLE_DOLPHIN_MEMORY_WIN_H
#define RETROCONSOLE_DOLPHIN_MEMORY_WIN_H

#include "pe_import_win.h"

/* Dolphin names its private emulated RAM using only the Windows process ID.
 * Give each loaded Dolphin module an anonymous mapping instead. */
static HANDLE WINAPI dolphin_create_mapping_a(HANDLE file, LPSECURITY_ATTRIBUTES security,
        DWORD protect, DWORD high, DWORD low, LPCSTR name)
{
    char expected[32];
    snprintf(expected, sizeof(expected), "dolphin-emu.%lu", GetCurrentProcessId());
    if (file == INVALID_HANDLE_VALUE && name && strcmp(name, expected) == 0) {
        fprintf(stderr, "[hlg-win] Dolphin RAM mapping isolated (ANSI)\n");
        name = NULL;
    }
    return CreateFileMappingA(file, security, protect, high, low, name);
}

static HANDLE WINAPI dolphin_create_mapping_w(HANDLE file, LPSECURITY_ATTRIBUTES security,
        DWORD protect, DWORD high, DWORD low, LPCWSTR name)
{
    wchar_t expected[32];
    swprintf(expected, sizeof(expected) / sizeof(expected[0]), L"dolphin-emu.%lu", GetCurrentProcessId());
    if (file == INVALID_HANDLE_VALUE && name && wcscmp(name, expected) == 0) {
        fprintf(stderr, "[hlg-win] Dolphin RAM mapping isolated (Unicode)\n");
        name = NULL;
    }
    return CreateFileMappingW(file, security, protect, high, low, name);
}

__declspec(dllexport) int hlg_isolate_dolphin_memory(LPCWSTR path)
{
    HMODULE module = GetModuleHandleW(path);
    int ansi = hlg_replace_import(module, "CreateFileMappingA", (void *)dolphin_create_mapping_a);
    int wide = hlg_replace_import(module, "CreateFileMappingW", (void *)dolphin_create_mapping_w);
    return ansi < 0 || wide < 0 ? 0 : ansi + wide;
}

#endif
