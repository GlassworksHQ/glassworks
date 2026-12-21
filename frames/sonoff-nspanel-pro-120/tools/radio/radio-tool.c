// SPDX-License-Identifier: MIT
// One bounded transaction on the 120's UART. Only the root supervisor supplies
// input, from its private, digest-checked snapshot. Never print radio payloads.
#define _DEFAULT_SOURCE
#include <fcntl.h>
#include <poll.h>
#include <stdint.h>
#include <stdio.h>
#include <stdlib.h>
#include <string.h>
#include <sys/ioctl.h>
#include <termios.h>
#include <unistd.h>

typedef uint8_t byte;
static int uart;
static void send_bytes(const void *data, size_t n) {
    const byte *p = data;
    while (n) {
        ssize_t w = write(uart, p, n);
        if (w <= 0) exit(1);
        p += w;
        n -= w;
    }
    if (isatty(uart) && tcdrain(uart)) exit(1);
}
// Concatenation requires a string literal. Send its exact bytes without the terminator.
#define command(literal) send_bytes("" literal, sizeof("" literal) - 1)
static int next(int ms) {
    struct pollfd f = {uart, POLLIN, 0};
    byte c;
    if (poll(&f, 1, ms) != 1) return -1;
    // A single byte into a fresh scalar, never an offset into a shared buffer.
    return read(uart, &c, sizeof c) == 1 ? c : -1; // Flawfinder: ignore
}
static int expect(const char *s, int ms) {
    size_t n = 0;
    for (int i = 0; i < 4096; i++) {
        int c = next(ms);
        if (c < 0) break;
        n = c == s[n] ? n + 1 : (size_t)(c == s[0]);
        if (!s[n]) return 1;
    }
    return 0;
}

// ASH and XMODEM use CCITT with different seeds. Spinel uses reflected HDLC.
static uint16_t crc(const byte *p, size_t len, uint16_t v, int hdlc) {
    while (len--) {
        v ^= hdlc ? *p : *p << 8;
        p++;
        for (int i = 0; i < 8; i++)
            v = hdlc ? (v >> 1) ^ ((v & 1) ? 0x8408 : 0)
                     : (v << 1) ^ ((v & 0x8000) ? 0x1021 : 0);
    }
    return v;
}
static void whiten(byte *p, size_t len) {
    byte r = 0x42;
    while (len--) {
        *p++ ^= r;
        r = (r >> 1) ^ ((r & 1) ? 0xb8 : 0);
    }
}
static void frame(int spinel, byte *p, size_t n) {
    byte out[64];
    size_t len = 0;
    if (n > 28) exit(1);
    if (spinel) out[len++] = 0x7e;
    else if (!(p[0] & 0x80)) whiten(p + 1, n - 1);
    uint16_t f = crc(p, n, 0xffff, spinel);
    if (spinel) f = ~f;
    for (size_t i = 0; i < n + 2; i++) {
        byte b = i < n ? p[i] : ((i == n) == spinel ? f & 255 : f >> 8);
        if (b == 0x7e || b == 0x7d || b == 0x11 || b == 0x13 || b == 0xf8 ||
            (!spinel && (b == 0x18 || b == 0x1a))) {
            out[len++] = 0x7d;
            b ^= 0x20;
        }
        out[len++] = b;
    }
    out[len++] = 0x7e;
    send_bytes(out, len);
}
static byte reply[512];
static int receive(int spinel, int timeout_ms) {
    int n = 0, escaped = 0;
    for (;;) {
        int c = next(timeout_ms);
        if (c < 0 || n >= (int)sizeof reply) return -1;
        if (!spinel && c == 0x1a) {
            n = escaped = 0;
        } else if (c == 0x7e) {
            if (n >= 3 && crc(reply, n, 0xffff, spinel) == (spinel ? 0xf0b8 : 0)) {
                if (spinel || reply[0] == 0xc1) return n - 2;
                if (!(reply[0] & 0x80)) {
                    whiten(reply + 1, n - 3);
                    return n - 2;
                }
            }
            n = escaped = 0;
        } else if (c == 0x7d) escaped = 1;
        else {
            reply[n++] = c ^ (escaped ? 0x20 : 0);
            escaped = 0;
        }
    }
}
static int spinel_probe(void) {
    byte req[] = {0x81, 2, 2};
    static const char version[] = "\x81\x06\x02" "SL-OPENTHREAD/3.1.1.1_GitHub-fb274efe6";
    frame(1, req, sizeof req);
    for (int i = 0; i < 8; i++) {
        int n = receive(1, 1200);
        if (n < 0) break;
        if (n >= (int)sizeof version && !memcmp(reply, version, sizeof version - 1) &&
            (reply[sizeof version - 1] == 0 || reply[sizeof version - 1] == ';')) return 1;
    }
    return 0;
}

// A fresh ASH session with synchronous requests only. Reject unexpected
// callbacks, lengths, sequence numbers and response formats.
static byte seq;
static int ezsp(byte id, byte arg, int args) {
    byte req[] = {(byte)(seq * 17), seq, 0, 1, id, 0, arg, 0};
    if (!seq) { req[3] = 0; req[4] = 14; }
    frame(0, req, seq ? 6 + args : 5);
    int n = receive(0, 1200);
    if (n < 5 || (reply[0] & 0x77) != seq * 17 + 1 ||
        reply[1] != seq || (reply[2] & 0x98) != 0x80) return -1;
    if (seq && (n < 6 || reply[3] != 1 || reply[4] != id || reply[5])) return -1;
    byte ack[] = {(byte)(0x81 + seq)};
    frame(0, ack, 1);
    seq++;
    return n;
}
static int ncp_probe(void) {
    command("\x1a\xc0\x38\xbc\x7e");
    seq = 0;
    return receive(0, 2500) == 3 && reply[0] == 0xc1 && reply[1] == 2 &&
        ezsp(0, 0, 0) == 8 && reply[3] == 0 && reply[4] == 14 && reply[5] == 2 &&
        ezsp(0xaa, 0x11, 1) >= 17 && !memcmp(reply + 6, "\0\0\0\0", 4) &&
        reply[10] >= 6 && !memcmp(reply + 11, "\x8d\x01\x08\0\x02\0", 6);
}
static int empty_network(void) {
    // Immediately after reset even a commissioned NCP can report NO_NETWORK.
    // Require SL_STATUS_NOT_JOINED from networkInit before asking networkState.
    return ezsp(0x17, 0, 2) == 10 && !memcmp(reply + 6, "\x17\0\0\0", 4) &&
           ezsp(0x18, 0, 0) == 7 && reply[6] == 0;
}
static int router_probe(void) {
    command("\r\n");
    if (!expect("zigbee_router>", 600)) return 0;
    command("version\r\n");
    return expect("stack ver. [9.1.1 GA build 0]", 800) && expect("zigbee_router>", 800);
}
// Exit 3 means the running app was left in place, before any reboot command.
enum { UNSUPPORTED_BOOTLOADER = 3 };
static int gecko2(void) {
    return expect("Gecko Bootloader v2.", 1500);
}
static int menu(void) {
    command("\n3");
    return gecko2() && expect("\r\n1. upload gbl\r\n2. run\r\n", 500) && expect("BL > ", 500);
}
static int upload(void) {
    byte block[133] = {1, 0};
    if (!menu()) return 0;
    command("1");
    if (!expect("C", 4000)) return 0;
    for (;;) {
        memset(block + 3, 0xff, 128);
        size_t n = fread(block + 3, 1, 128, stdin);
        if (ferror(stdin)) return 0;
        if (!n) break;
        block[1]++;
        block[2] = ~block[1];
        uint16_t sum = crc(block + 3, 128, 0, 0);
        block[131] = sum >> 8;
        block[132] = sum & 255;
        for (int tries = 0; ; tries++) {
            send_bytes(block, sizeof block);
            int ack = next(5000);
            if (ack == 6) break;
            if (tries == 3 || (ack != 0x15 && ack != -1)) return 0;
        }
    }
    command("\x04");
    return next(5000) == 6 && expect("Serial upload complete", 5000) &&
        (expect("BL > ", 1500) || menu());
}
static int transaction(const char *op) {
    if (!strcmp(op, "cancel")) {
        command("\x18\x18");
        sleep(1);
    } else if (!strcmp(op, "probe")) {
        if (spinel_probe()) puts("rcp");
        else if (ncp_probe()) puts("ncp");
        else if (router_probe()) puts("router");
        else if (menu()) puts("gecko");
        else return 0;
    } else if (!strcmp(op, "empty")) return ncp_probe() && empty_network();
    else if (!strcmp(op, "enter-ncp")) {
        if (!ncp_probe()) return 0;
        // EZSP v14 getStandaloneBootloaderVersionPlatMicroPhy: little-endian
        // version (0x2502 for 2.5.2), then platform, micro and PHY. No status byte.
        if (ezsp(0x91, 0, 0) != 11 || (reply[7] >> 4) != 2) exit(UNSUPPORTED_BOOTLOADER);
        byte launch[] = {(byte)(seq * 17), seq, 0, 1, 0x8f, 0, 1};
        frame(0, launch, sizeof launch);
    } else if (!strcmp(op, "enter-rcp")) {
        if (!spinel_probe()) return 0;
        byte reset[] = {0x80, 1, 3};
        frame(1, reset, sizeof reset);
    } else if (!strcmp(op, "upload")) return upload();
    else if (!strcmp(op, "menu")) return menu();
    else if (!strcmp(op, "run")) {
        if (!menu()) return 0;
        command("2");
    } else {
        if (!router_probe()) return 0;
        if (!strcmp(op, "enter-router")) {
            command("bootloader info\r\n");
            if (!gecko2() || !expect("zigbee_router>", 800)) exit(UNSUPPORTED_BOOTLOADER);
            command("bootloader reboot\r\n");
        }
        else if (!strcmp(op, "join")) command("plugin network-steering start 0\r\n");
        else if (!strcmp(op, "leave")) command("network leave\r\n");
        else if (!strcmp(op, "state")) {
            command("info\r\n");
            static const char *states[] = {"not joined", "joining", "in a network as a router", "parent lost", "leaving"};
            if (!expect("nodeType [", 1000)) return 0;
            int type = next(500);
            if (type == '0') {
                if (!expect("x02]", 500)) return 0;
            } else if (type != 'u' || !expect("nknown]", 500)) return 0;
            if (!expect("network state [0", 1000)) return 0;
            int state = next(500) - '0';
            if (state < 0 || state > 4 || next(500) != ']') return 0;
            if (state == 2 && type != '0') return 0;
            puts(states[state]);
        } else return 0;
    }
    return 1;
}
// Only plain GBL3 application images. Reject every other tag (including
// bootloader, secure element and compressed writes) before opening the UART.
static uint32_t le32(const byte *p) {
    return p[0] | (uint32_t)p[1] << 8 | (uint32_t)p[2] << 16 | (uint32_t)p[3] << 24;
}
static int valid_gbl(uint32_t base, uint32_t limit) {
    static byte image[0x100000];
    size_t size = fread(image, 1, sizeof image, stdin);
    if (!feof(stdin) || ferror(stdin) || size < 16 ||
        le32(image) != 0x03a617eb || le32(image + 4) != 8 ||
        le32(image + 8) != 0x03000000 || le32(image + 12) != 0) return 0;
    uint32_t end = base;
    int application = 0;
    for (size_t pos = 16; size - pos >= 8;) {
        uint32_t tag = le32(image + pos), len = le32(image + pos + 4);
        pos += 8;
        if (len > size - pos) return 0;
        const byte *data = image + pos;
        pos += len;
        switch (tag) {
        case 0xf40a0af4: // APPLICATION
            if (application || len != 28) return 0;
            application = 1;
            break;
        case 0xf60808f6: // METADATA
            break;
        case 0xfd0303fd: // ERASEPROG
        case 0xfe0101fe: { // PROGRAM
            if (!application || len <= 4 || len % 4) return 0;
            uint32_t addr = le32(data);
            // Keep the bootloader below base and SONOFF NVM3 at limit intact.
            if (addr % 4 || addr < end || (end == base && addr != base) ||
                addr >= limit || len - 4 > limit - addr) return 0;
            end = addr + len - 4;
            break;
        }
        case 0xfc0404fc: { // END, including the stored CRC32
            if (len != 4 || end == base || size - pos != (4 - pos % 4) % 4) return 0;
            for (size_t i = pos; i < size; i++) if (image[i] != 0xff) return 0;
            uint32_t sum = UINT32_MAX;
            for (size_t i = 0; i < pos; i++) {
                sum ^= image[i];
                for (int bit = 0; bit < 8; bit++)
                    sum = (sum >> 1) ^ ((sum & 1) ? 0xedb88320u : 0);
            }
            return ~sum == 0x2144df1c;
        }
        default: return 0;
        }
    }
    return 0;
}
int main(int argc, char **argv) {
    if (argc == 2 && !strcmp(argv[1], "validate-gbl")) return !valid_gbl(0x4000, 0xb6000);
    if (argc == 2 && !strcmp(argv[1], "validate-gbl-mg24")) return !valid_gbl(0x08006000, 0x08176000);
    if (argc != 3) return 2;
    alarm(!strcmp(argv[2], "upload") ? 180 : 12);
    if (strcmp(argv[1], "/dev/ttyS5")) return 2;
    // Fixed panel UART in root-owned /dev, with symlink traversal disabled.
    uart = open("/dev/ttyS5", O_RDWR | O_NOCTTY | O_NONBLOCK | O_NOFOLLOW | O_CLOEXEC); // Flawfinder: ignore
    struct termios t;
    if (uart < 0 || ioctl(uart, TIOCEXCL) || tcgetattr(uart, &t)) return 1;
    cfmakeraw(&t);
    t.c_cflag &= ~(CSIZE | PARENB | CSTOPB | CRTSCTS);
    t.c_cflag |= CS8 | CLOCAL | CREAD;
    t.c_iflag &= ~(IXON | IXOFF | IXANY);
    t.c_cc[VMIN] = 1;
    t.c_cc[VTIME] = 0;
    if (cfsetspeed(&t, B115200) || tcsetattr(uart, TCSANOW, &t) ||
        fcntl(uart, F_SETFL, 0) || tcflush(uart, TCIOFLUSH)) return 1;
    return !transaction(argv[2]);
}
