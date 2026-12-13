/* glassworks_serial_bridge: one TCP client <-> one serial port, raw bytes both ways.
 *
 * SPDX-License-Identifier: MIT
 * Copyright (c) 2026 The Glassworks authors
 *
 * The NSPanel Pro 120's Zigbee coordinator mode (frames/sonoff-nspanel-pro-120/research/hardware.md,
 * "Zigbee coordinator over TCP") hands the radio's UART to Home Assistant's ZHA as `socket://<panel>:<port>`.
 * socat and ser2net are GPL, so the frame ships this instead. It does one job:
 *
 *   - opens the serial device once, exclusively (TIOCEXCL), and sets raw 8N1 at the given baud with the
 *     given flow control, then reads the settings back and refuses to run if the driver changed them;
 *   - listens on one TCP port and serves one client at a time. A second client is closed at once
 *     (or, with --takeover, replaces the first). Bytes the radio sends while nobody is connected are
 *     read and dropped, and both serial queues are flushed when a client connects, so a new client never
 *     sees the end of the previous session;
 *   - on SIGTERM, SIGINT or SIGHUP closes the client, puts the port's original settings back and exits 0.
 *     A serial port that fails (EOF, EIO) exits 1 so the supervisor can restart it.
 *
 * No shell, no exec, no files written, no addresses logged (the agent reads the peer from the kernel).
 *
 *   glassworks_serial_bridge --device /dev/ttyS5 --baud 115200 --flow rtscts --port 6638 [--bind ADDR]
 *                            [--takeover] [--keepalive IDLE,INTVL,CNT]
 *
 * Exit status: 0 clean shutdown, 1 runtime failure, 2 usage.
 */
#define _DEFAULT_SOURCE
#define _DARWIN_C_SOURCE
#include <errno.h>
#include <fcntl.h>
#include <netdb.h>
#include <netinet/in.h>
#include <netinet/tcp.h>
#include <poll.h>
#include <signal.h>
#include <stdarg.h>
#include <stdio.h>
#include <stdlib.h>
#include <string.h>
#include <sys/ioctl.h>
#include <sys/socket.h>
#include <sys/types.h>
#include <termios.h>
#include <unistd.h>

#define BUF_SIZE 4096
#define PROG "glassworks_serial_bridge"

static volatile sig_atomic_t stop_signal;

static void on_signal(int sig) { stop_signal = sig; }

static void logf_(const char *fmt, ...) {
    va_list ap;
    va_start(ap, fmt);
    fputs(PROG ": ", stderr);
    vfprintf(stderr, fmt, ap);
    fputc('\n', stderr);
    va_end(ap);
}

static void usage(void) {
    fputs("usage: " PROG " --device PATH --baud N --flow none|rtscts|xonxoff --port N\n"
          "       [--bind ADDR] [--takeover] [--keepalive IDLE,INTVL,CNT]\n", stderr);
}

struct speed { long baud; speed_t code; };
static const struct speed speeds[] = {
    {9600, B9600}, {19200, B19200}, {38400, B38400}, {57600, B57600}, {115200, B115200},
#ifdef B230400
    {230400, B230400},
#endif
#ifdef B460800
    {460800, B460800},
#endif
#ifdef B921600
    {921600, B921600},
#endif
};

enum flow { FLOW_NONE, FLOW_RTSCTS, FLOW_XONXOFF };

struct opts {
    const char *device, *bind;
    long baud;
    speed_t speed;
    enum flow flow;
    int port, takeover, ka_idle, ka_intvl, ka_cnt;
};

/* A decimal number in [lo, hi], the whole string, or -1. */
static long number(const char *s, long lo, long hi) {
    char *end;
    long v;
    if (!s || !*s || *s == '-' || *s == '+') return -1;
    errno = 0;
    v = strtol(s, &end, 10);
    if (errno || *end || v < lo || v > hi) return -1;
    return v;
}

static int parse(int argc, char **argv, struct opts *o) {
    int i;
    size_t k;
    memset(o, 0, sizeof *o);
    o->baud = -1;
    o->port = -1;
    o->flow = (enum flow)-1;
    o->ka_idle = 30; o->ka_intvl = 10; o->ka_cnt = 3;
    for (i = 1; i < argc; i++) {
        const char *a = argv[i], *v = i + 1 < argc ? argv[i + 1] : NULL;
        if (!strcmp(a, "--takeover")) { o->takeover = 1; continue; }
        if (!v) { logf_("%s needs a value", a); return -1; }
        i++;
        if (!strcmp(a, "--device")) o->device = v;
        else if (!strcmp(a, "--bind")) o->bind = v;
        else if (!strcmp(a, "--baud")) {
            o->baud = number(v, 1, 4000000);
            for (k = 0; k < sizeof speeds / sizeof speeds[0]; k++)
                if (speeds[k].baud == o->baud) break;
            if (k == sizeof speeds / sizeof speeds[0]) { logf_("unsupported baud '%s'", v); return -1; }
            o->speed = speeds[k].code;
        } else if (!strcmp(a, "--flow")) {
            if (!strcmp(v, "none")) o->flow = FLOW_NONE;
            else if (!strcmp(v, "rtscts")) o->flow = FLOW_RTSCTS;
            else if (!strcmp(v, "xonxoff")) o->flow = FLOW_XONXOFF;
            else { logf_("unknown flow control '%s'", v); return -1; }
        } else if (!strcmp(a, "--port")) {
            if ((o->port = (int)number(v, 0, 65535)) < 0) { logf_("bad port '%s'", v); return -1; }
        } else if (!strcmp(a, "--keepalive")) {
            char buf[64], *p1, *p2;
            if (strlen(v) >= sizeof buf) { logf_("bad keepalive '%s'", v); return -1; }
            strcpy(buf, v);
            p1 = strchr(buf, ',');
            p2 = p1 ? strchr(p1 + 1, ',') : NULL;
            if (!p1 || !p2) { logf_("bad keepalive '%s'", v); return -1; }
            *p1++ = 0; *p2++ = 0;
            o->ka_idle = (int)number(buf, 1, 7200);
            o->ka_intvl = (int)number(p1, 1, 600);
            o->ka_cnt = (int)number(p2, 1, 20);
            if (o->ka_idle < 0 || o->ka_intvl < 0 || o->ka_cnt < 0) { logf_("bad keepalive '%s'", v); return -1; }
        } else { logf_("unknown option '%s'", a); return -1; }
    }
    if (!o->device || o->baud < 0 || o->port < 0 || o->flow == (enum flow)-1) {
        logf_("--device, --baud, --flow and --port are required");
        return -1;
    }
    return 0;
}

static int set_nonblock(int fd) {
    int fl = fcntl(fd, F_GETFL);
    if (fl < 0 || fcntl(fd, F_SETFL, fl | O_NONBLOCK) < 0) return -1;
    return fcntl(fd, F_SETFD, FD_CLOEXEC);
}

/* The flags this bridge sets and then checks on the read-back. */
static int termios_matches(const struct termios *t, const struct opts *o) {
    tcflag_t want_c = CS8 | CREAD | CLOCAL | (o->flow == FLOW_RTSCTS ? CRTSCTS : 0);
    tcflag_t mask_c = CSIZE | PARENB | CSTOPB | CREAD | CLOCAL | CRTSCTS;
    tcflag_t want_i = o->flow == FLOW_XONXOFF ? (IXON | IXOFF) : 0;
    tcflag_t mask_i = IXON | IXOFF | IXANY | ICRNL | INLCR | IGNCR | ISTRIP | BRKINT | PARMRK | INPCK;
    if ((t->c_cflag & mask_c) != want_c) return 0;
    if ((t->c_iflag & mask_i) != want_i) return 0;
    if (t->c_oflag & OPOST) return 0;
    if (t->c_lflag & (ICANON | ECHO | ECHONL | ISIG | IEXTEN)) return 0;
    if (cfgetispeed(t) != o->speed || cfgetospeed(t) != o->speed) return 0;
    return 1;
}

static int open_serial(const struct opts *o, struct termios *saved) {
    struct termios t;
    int fd = open(o->device, O_RDWR | O_NOCTTY | O_NONBLOCK);
    if (fd < 0) { logf_("cannot open %s: %s", o->device, strerror(errno)); return -1; }
    if (fcntl(fd, F_SETFD, FD_CLOEXEC) < 0 || !isatty(fd)) {
        logf_("%s is not a serial port", o->device);
        close(fd);
        return -1;
    }
    if (ioctl(fd, TIOCEXCL) < 0) {
        logf_("cannot take %s exclusively: %s", o->device, strerror(errno));
        close(fd);
        return -1;
    }
    if (tcgetattr(fd, saved) < 0) { logf_("tcgetattr: %s", strerror(errno)); close(fd); return -1; }
    t = *saved;
    cfmakeraw(&t);
    t.c_cflag &= ~(CSIZE | PARENB | CSTOPB | CRTSCTS);
    t.c_cflag |= CS8 | CREAD | CLOCAL;
    t.c_iflag &= ~(IXON | IXOFF | IXANY);
    if (o->flow == FLOW_RTSCTS) t.c_cflag |= CRTSCTS;
    if (o->flow == FLOW_XONXOFF) t.c_iflag |= IXON | IXOFF;
    t.c_cc[VMIN] = 1;
    t.c_cc[VTIME] = 0;
    if (cfsetispeed(&t, o->speed) < 0 || cfsetospeed(&t, o->speed) < 0 || tcsetattr(fd, TCSANOW, &t) < 0) {
        logf_("cannot set %s to %ld baud: %s", o->device, o->baud, strerror(errno));
        goto fail;
    }
    /* tcsetattr succeeds when any one change took: read the settings back. */
    if (tcgetattr(fd, &t) < 0 || !termios_matches(&t, o)) {
        logf_("%s did not keep raw 8N1 at %ld baud with the flow control asked for", o->device, o->baud);
        goto fail;
    }
    tcflush(fd, TCIOFLUSH);
    return fd;
fail:
    tcsetattr(fd, TCSANOW, saved);
    close(fd);
    return -1;
}

/* A listening socket for one numeric address, or -1 with errno set. */
static int listen_on(const char *host, const char *port, int family, int dual_stack) {
    struct addrinfo hints, *res = NULL;
    int fd, one = 1, zero = 0, rc, err;
    memset(&hints, 0, sizeof hints);
    hints.ai_family = family;
    hints.ai_socktype = SOCK_STREAM;
    hints.ai_flags = AI_PASSIVE | AI_NUMERICHOST | AI_NUMERICSERV;
    if ((rc = getaddrinfo(host, port, &hints, &res)) != 0) {
        logf_("bad bind address '%s': %s", host, gai_strerror(rc));
        errno = EINVAL;
        return -1;
    }
    fd = socket(res->ai_family, res->ai_socktype, res->ai_protocol);
    if (fd >= 0) {
        setsockopt(fd, SOL_SOCKET, SO_REUSEADDR, &one, sizeof one);
        if (dual_stack) setsockopt(fd, IPPROTO_IPV6, IPV6_V6ONLY, &zero, sizeof zero);
        if (bind(fd, res->ai_addr, res->ai_addrlen) < 0 || listen(fd, 4) < 0 || set_nonblock(fd) < 0) {
            err = errno;
            close(fd);
            fd = -1;
            errno = err;
        }
    }
    freeaddrinfo(res);
    return fd;
}

/* --bind ADDR, or every address: IPv6 and IPv4 on one socket, IPv4 alone on a kernel without IPv6. */
static int open_listener(const struct opts *o) {
    char port[8];
    int fd;
    snprintf(port, sizeof port, "%d", o->port);
    if (o->bind) fd = listen_on(o->bind, port, AF_UNSPEC, 0);
    else {
        fd = listen_on("::", port, AF_INET6, 1);
        if (fd < 0 && (errno == EAFNOSUPPORT || errno == EADDRNOTAVAIL)) fd = listen_on("0.0.0.0", port, AF_INET, 0);
    }
    if (fd < 0) { logf_("cannot listen on port %d: %s", o->port, strerror(errno)); return -1; }
    {
        struct sockaddr_storage ss;
        socklen_t len = sizeof ss;
        char h[NI_MAXHOST], s[NI_MAXSERV];
        if (getsockname(fd, (struct sockaddr *)&ss, &len) == 0 &&
            getnameinfo((struct sockaddr *)&ss, len, h, sizeof h, s, sizeof s, NI_NUMERICHOST | NI_NUMERICSERV) == 0)
            logf_("listening on %s port %s", h, s);
    }
    return fd;
}

static void tune_client(int fd, const struct opts *o) {
    int one = 1;
    setsockopt(fd, IPPROTO_TCP, TCP_NODELAY, &one, sizeof one);
    setsockopt(fd, SOL_SOCKET, SO_KEEPALIVE, &one, sizeof one);
#ifdef SO_NOSIGPIPE
    setsockopt(fd, SOL_SOCKET, SO_NOSIGPIPE, &one, sizeof one);
#endif
#if defined(TCP_KEEPIDLE)
    setsockopt(fd, IPPROTO_TCP, TCP_KEEPIDLE, &o->ka_idle, sizeof o->ka_idle);
#elif defined(TCP_KEEPALIVE)
    setsockopt(fd, IPPROTO_TCP, TCP_KEEPALIVE, &o->ka_idle, sizeof o->ka_idle);
#endif
#ifdef TCP_KEEPINTVL
    setsockopt(fd, IPPROTO_TCP, TCP_KEEPINTVL, &o->ka_intvl, sizeof o->ka_intvl);
#endif
#ifdef TCP_KEEPCNT
    setsockopt(fd, IPPROTO_TCP, TCP_KEEPCNT, &o->ka_cnt, sizeof o->ka_cnt);
#endif
    (void)o;
}

struct buf { unsigned char d[BUF_SIZE]; size_t off, len; };

/* Writes what is pending; 0 when all or some of it went (or the fd isn't ready), -1 on a real error. */
static int flush_buf(int fd, struct buf *b) {
    while (b->len) {
        ssize_t n = write(fd, b->d + b->off, b->len);
        if (n < 0) {
            if (errno == EINTR) continue;
            if (errno == EAGAIN || errno == EWOULDBLOCK) return 0;
            return -1;
        }
        b->off += (size_t)n;
        b->len -= (size_t)n;
    }
    b->off = 0;
    return 0;
}

/* Fills an empty buffer from fd: 1 read some, 0 nothing yet, -1 EOF or error. */
static int fill_buf(int fd, struct buf *b) {
    ssize_t n;
    do n = read(fd, b->d, sizeof b->d); while (n < 0 && errno == EINTR);
    if (n > 0) { b->off = 0; b->len = (size_t)n; return 1; }
    if (n < 0 && (errno == EAGAIN || errno == EWOULDBLOCK)) return 0;
    return -1;
}

int main(int argc, char **argv) {
    struct opts o;
    struct termios saved;
    struct sigaction sa;
    struct buf to_net, to_tty;
    int tty, lfd, cfd = -1, rc = 0;

    if (parse(argc, argv, &o) < 0) { usage(); return 2; }

    memset(&sa, 0, sizeof sa);
    sa.sa_handler = on_signal; /* no SA_RESTART: poll() returns EINTR */
    sigemptyset(&sa.sa_mask);
    sigaction(SIGTERM, &sa, NULL);
    sigaction(SIGINT, &sa, NULL);
    sigaction(SIGHUP, &sa, NULL);
    signal(SIGPIPE, SIG_IGN);

    if ((tty = open_serial(&o, &saved)) < 0) return 1;
    if ((lfd = open_listener(&o)) < 0) { tcsetattr(tty, TCSANOW, &saved); close(tty); return 1; }
    logf_("%s at %ld baud, flow %s", o.device, o.baud,
          o.flow == FLOW_RTSCTS ? "rtscts" : o.flow == FLOW_XONXOFF ? "xonxoff" : "none");
    to_net.len = to_tty.len = 0;
    to_net.off = to_tty.off = 0;

    while (!stop_signal) {
        struct pollfd p[3];
        int n;
        p[0].fd = lfd; p[0].events = POLLIN; p[0].revents = 0;
        p[1].fd = tty; p[1].events = 0; p[1].revents = 0;
        p[2].fd = cfd; p[2].events = 0; p[2].revents = 0;
        if (cfd < 0 || !to_net.len) p[1].events |= POLLIN; /* with no client, read to drop */
        if (to_tty.len) p[1].events |= POLLOUT;
        if (cfd >= 0) {
            if (!to_tty.len) p[2].events |= POLLIN;
            if (to_net.len) p[2].events |= POLLOUT;
        }
        n = poll(p, cfd >= 0 ? 3 : 2, -1);
        if (n < 0) {
            if (errno == EINTR) continue;
            logf_("poll: %s", strerror(errno));
            rc = 1;
            break;
        }
        if (p[1].revents & (POLLERR | POLLNVAL)) { logf_("serial port failed"); rc = 1; break; }
        if ((p[1].revents & (POLLIN | POLLHUP)) && !to_net.len) {
            int r = fill_buf(tty, &to_net);
            if (r < 0) { logf_("serial port closed"); rc = 1; break; }
            if (cfd < 0) to_net.len = 0;
        }
        if (cfd >= 0 && (p[2].revents & (POLLIN | POLLHUP | POLLERR)) && !to_tty.len) {
            int r = fill_buf(cfd, &to_tty);
            if (r < 0) {
                logf_("client gone");
                close(cfd);
                cfd = -1;
                to_net.len = to_tty.len = 0;
            }
        }
        if (to_tty.len && flush_buf(tty, &to_tty) < 0) { logf_("serial write: %s", strerror(errno)); rc = 1; break; }
        if (cfd >= 0 && to_net.len && flush_buf(cfd, &to_net) < 0) {
            logf_("client gone");
            close(cfd);
            cfd = -1;
            to_net.len = to_tty.len = 0;
        }
        if (p[0].revents & POLLIN) {
            int nfd = accept(lfd, NULL, NULL);
            if (nfd >= 0) {
                if (cfd >= 0 && !o.takeover) {
                    logf_("refused a second client");
                    close(nfd);
                } else {
                    if (cfd >= 0) { logf_("a new client replaces the old one"); close(cfd); }
                    if (set_nonblock(nfd) < 0) { close(nfd); continue; }
                    tune_client(nfd, &o);
                    cfd = nfd;
                    to_net.len = to_tty.len = 0;
                    tcflush(tty, TCIOFLUSH);
                    logf_("client connected");
                }
            }
        }
    }
    if (cfd >= 0) close(cfd);
    close(lfd);
    tcflush(tty, TCIOFLUSH);
    tcsetattr(tty, TCSANOW, &saved);
    close(tty);
    if (stop_signal) logf_("stopped by signal %d", (int)stop_signal);
    return rc;
}
