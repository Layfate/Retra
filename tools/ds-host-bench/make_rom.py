"""Writes a tiny homebrew-style DS ROM for the host benchmark.

The ARM9 keeps main RAM busy (a 1 MiB copy loop, so every rewind snapshot
carries changing data) and the ARM7 idles. No game code or data from any
commercial cartridge is involved.
"""
import struct
import sys


def crc16(data: bytes) -> int:
    crc = 0xFFFF
    for b in data:
        crc ^= b
        for _ in range(8):
            crc = (crc >> 1) ^ 0xA001 if crc & 1 else crc >> 1
    return crc


def arm9_code() -> bytes:
    # outer: r0 = 0x02100000 (source), r1 = 0x02200000 (dest), r2 = 0x40000 words
    # inner: ldr r3,[r0],#4 ; add r3,r3,#1 ; str r3,[r1],#4 ; subs r2,r2,#1 ; bne inner ; b outer
    words = [
        0xE3A00602,  # mov r0, #0x02000000 + ...: mov r0, #0x200000 (rotated)
        0xE2800402,  # add r0, r0, #0x02000000
        0xE3A01822,  # mov r1, #0x220000
        0xE2811402,  # add r1, r1, #0x02000000 -> 0x02220000
        0xE3A02701,  # mov r2, #0x40000
        0xE4903004,  # ldr r3, [r0], #4
        0xE2833001,  # add r3, r3, #1
        0xE4813004,  # str r3, [r1], #4
        0xE2522001,  # subs r2, r2, #1
        0x1AFFFFFA,  # bne -> ldr
        0xEAFFFFF4,  # b -> start
    ]
    return b"".join(struct.pack("<I", w) for w in words)


def main(path: str) -> None:
    rom = bytearray(0x20000)
    arm9 = arm9_code()
    arm7 = struct.pack("<I", 0xEAFFFFFE)  # b .
    rom[0x0:0xC] = b"RETRABENCH\0\0"
    rom[0xC:0x10] = b"RTRB"
    rom[0x10:0x12] = b"01"
    struct.pack_into("<IIII", rom, 0x20, 0x200, 0x02000000, 0x02000000, 0x200)
    struct.pack_into("<IIII", rom, 0x30, 0x400, 0x02380000, 0x02380000, 0x200)
    struct.pack_into("<I", rom, 0x80, 0x600)
    struct.pack_into("<I", rom, 0x84, 0x200)
    rom[0x200:0x200 + len(arm9)] = arm9
    rom[0x400:0x400 + len(arm7)] = arm7
    struct.pack_into("<H", rom, 0x15E, crc16(bytes(rom[0:0x15E])))
    with open(path, "wb") as f:
        f.write(rom)


if __name__ == "__main__":
    main(sys.argv[1] if len(sys.argv) > 1 else "bench.nds")
