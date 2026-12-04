// The download app in pause_test: connects to a "flow.py serve" server and reads as fast as it can.
//   flow_client <host> <port> <seconds> <delay> [reconnect]
// It waits <delay> seconds before it connects. With "reconnect" it acts like a download manager: when the connection
// drops it connects again (after a second) and carries on, until the time is up.
// Its own exe, so pausing (or freezing) it never touches anything else running on this PC.
#define WIN32_LEAN_AND_MEAN
#include <winsock2.h>
#include <ws2tcpip.h>
#include <windows.h>
#include <cstdlib>
#include <cstring>

int main(int argc, char** argv) {
    if (argc < 5) return 2;
    const DWORD seconds = DWORD(atoi(argv[3])), delay = DWORD(atoi(argv[4]));
    const bool reconnect = argc > 5 && strcmp(argv[5], "reconnect") == 0;
    Sleep(delay * 1000);
    WSADATA wsa;
    if (WSAStartup(MAKEWORD(2, 2), &wsa) != 0) return 1;
    addrinfo hints{}, *found = nullptr;
    hints.ai_family = AF_INET;
    hints.ai_socktype = SOCK_STREAM;
    if (getaddrinfo(argv[1], argv[2], &hints, &found) != 0 || !found) return 1;
    static char buf[1 << 16];
    const ULONGLONG end = GetTickCount64() + seconds * 1000ull;
    bool first = true;
    while (GetTickCount64() < end && (first || reconnect)) {
        if (!first) Sleep(1000);
        first = false;
        SOCKET s = socket(found->ai_family, found->ai_socktype, found->ai_protocol);
        if (s == INVALID_SOCKET) return 1;
        if (connect(s, found->ai_addr, int(found->ai_addrlen)) != 0) {
            closesocket(s);
            if (!reconnect) return 1;
            continue;
        }
        DWORD timeout = 1000;
        setsockopt(s, SOL_SOCKET, SO_RCVTIMEO, reinterpret_cast<const char*>(&timeout), sizeof(timeout));
        while (GetTickCount64() < end) {
            const int got = recv(s, buf, sizeof(buf), 0);
            if (got == 0 || (got < 0 && WSAGetLastError() != WSAETIMEDOUT)) break;
        }
        closesocket(s);
    }
    WSACleanup();
    return 0;
}
