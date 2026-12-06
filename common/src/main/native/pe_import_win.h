#ifndef RETROCONSOLE_PE_IMPORT_WIN_H
#define RETROCONSOLE_PE_IMPORT_WIN_H

/* Replace a named import in one already loaded module. */
static int hlg_replace_import(HMODULE handle, const char *function, void *replacement)
{
    BYTE *module = (BYTE *)handle;
    if (!module) return 0;
    const IMAGE_DOS_HEADER *dos = (const IMAGE_DOS_HEADER *)module;
    if (dos->e_magic != IMAGE_DOS_SIGNATURE) return 0;
    const IMAGE_NT_HEADERS *pe = (const IMAGE_NT_HEADERS *)(module + dos->e_lfanew);
    if (pe->Signature != IMAGE_NT_SIGNATURE) return 0;
    DWORD imports_rva = pe->OptionalHeader.DataDirectory[IMAGE_DIRECTORY_ENTRY_IMPORT].VirtualAddress;
    if (!imports_rva) return 0;

    int patched = 0;
    const IMAGE_IMPORT_DESCRIPTOR *imports = (const IMAGE_IMPORT_DESCRIPTOR *)(module + imports_rva);
    for (; imports->Name; imports++) {
        if (!imports->OriginalFirstThunk || !imports->FirstThunk) continue;
        const IMAGE_THUNK_DATA *names = (const IMAGE_THUNK_DATA *)(module + imports->OriginalFirstThunk);
        IMAGE_THUNK_DATA *addresses = (IMAGE_THUNK_DATA *)(module + imports->FirstThunk);
        for (; names->u1.AddressOfData; names++, addresses++) {
            if (IMAGE_SNAP_BY_ORDINAL(names->u1.Ordinal)) continue;
            const IMAGE_IMPORT_BY_NAME *import = (const IMAGE_IMPORT_BY_NAME *)(module + names->u1.AddressOfData);
            if (strcmp((const char *)import->Name, function) != 0) continue;
            if (addresses->u1.Function != (ULONG_PTR)replacement) {
                DWORD old;
                if (!VirtualProtect(addresses, sizeof(*addresses), PAGE_READWRITE, &old)) return -1;
                InterlockedExchangePointer((void *volatile *)&addresses->u1.Function, replacement);
                VirtualProtect(addresses, sizeof(*addresses), old, &old);
            }
            patched++;
        }
    }
    return patched;
}

#endif
