#define _GNU_SOURCE
#include <fcntl.h>
#include <stdlib.h>
#include <sys/socket.h>
#include <string.h>
#include <sys/time.h>
#include <unistd.h>

static int enforcing(void) {
    int file = open("/sys/fs/selinux/enforce", O_RDONLY | O_CLOEXEC);
    if (file < 0) return 0;
    char mode;
    int ok = read(file, &mode, 1) == 1 && mode == '1';
    close(file);
    return ok;
}

static void serve(int client) {
    struct ucred peer;
    socklen_t length = sizeof(peer);
    char label[128] = {0};
    socklen_t size = sizeof(label) - 1;
    const char domain[] = "u:r:neron_system_app:s0";
    const struct timeval limit = {.tv_usec = 100000};
    if (getsockopt(client, SOL_SOCKET, SO_PEERCRED, &peer, &length) || length != sizeof(peer)
            || peer.uid < 10000 || peer.uid > 19999
            || getsockopt(client, SOL_SOCKET, SO_PEERSEC, label, &size)
            || strncmp(label, domain, sizeof(domain) - 1)
            || (label[sizeof(domain) - 1] && label[sizeof(domain) - 1] != ':')
            || setsockopt(client, SOL_SOCKET, SO_RCVTIMEO, &limit, sizeof(limit))) return;
    unsigned char opcode;
    if (recv(client, &opcode, 1, 0) != 1 || !enforcing()) return;
    if (opcode == 1 && geteuid() == 0) send(client, "0", 1, MSG_NOSIGNAL);
    if (opcode == 2) send(client, "E", 1, MSG_NOSIGNAL);
}

int main(void) {
    const char *descriptor = getenv("ANDROID_SOCKET_neron_rootdiag");
    if (!descriptor || geteuid() != 0) return 1;
    int server = atoi(descriptor);
    if (server < 3 || listen(server, 4)) return 1;
    for (;;) {
        int client = accept4(server, NULL, NULL, SOCK_CLOEXEC);
        if (client < 0) return 1;
        serve(client);
        close(client);
    }
}
