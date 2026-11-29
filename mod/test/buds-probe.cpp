// Galaxy Buds feasibility probe (Phase C3, step 0). Read-only by default.
//
// Finds a paired Bluetooth device whose name contains "Buds", opens its Galaxy Buds RFCOMM service and
// prints every message the buds send for a while, decoded where the layout is known. Protocol facts
// (UUID, framing, message ids, byte offsets) follow the public notes of the Galaxy Buds Client project
// (GPL-3); this is an independent implementation, no code copied.
//
//   powershell -File mod\test\buds-probe.ps1                 listen 30 s
//   powershell -File mod\test\buds-probe.ps1 -Seconds 60
//   powershell -File mod\test\buds-probe.ps1 -Noise 1        also switch noise control (0 off, 1 ANC, 2 ambient)
//   powershell -File mod\test\buds-probe.ps1 -Name "Buds3"   pick a device by name
//   powershell -File mod\test\buds-probe.ps1 -Raw "132:01","132:00"
//                         send raw messages (id:hex payload), 3 s apart, and print which status bytes change
//
// The buds must be connected to THIS PC (not only to the phone), and Galaxy Buds Client must be closed:
// only one app can hold the connection.
#define WIN32_LEAN_AND_MEAN
#define NOMINMAX
#include <winsock2.h>
#include <ws2bth.h>
#include <windows.h>
#include <bluetoothapis.h>

#include <cstdint>
#include <cstdio>
#include <cstdlib>
#include <cwchar>
#include <string>
#include <vector>

namespace {

// Galaxy Buds2 / Buds2 Pro / FE / Buds3 / Buds3 Pro service. Older models use standard SPP.
const GUID kBudsService = {0x2e73a4ad, 0x332d, 0x41fc, {0x90, 0xe2, 0x16, 0xbe, 0xf0, 0x65, 0x23, 0xf2}};
const GUID kSppService = {0x00001101, 0x0000, 0x1000, {0x80, 0x00, 0x00, 0x80, 0x5f, 0x9b, 0x34, 0xfb}};

// CRC-16/XMODEM (polynomial 0x1021, initial value 0, not reflected), table built from the polynomial.
uint16_t Crc16(const uint8_t* data, size_t len) {
    static uint16_t table[256];
    static bool ready = false;
    if (!ready) {
        for (int i = 0; i < 256; ++i) {
            uint16_t c = uint16_t(i << 8);
            for (int b = 0; b < 8; ++b) c = (c & 0x8000) ? uint16_t((c << 1) ^ 0x1021) : uint16_t(c << 1);
            table[i] = c;
        }
        ready = true;
    }
    uint16_t crc = 0;
    for (size_t i = 0; i < len; ++i) crc = uint16_t((crc << 8) ^ table[((crc >> 8) ^ data[i]) & 0xFF]);
    return crc;
}

// 0xFD, header (u16 LE: bits 0-9 = id + payload + crc length), id, payload, crc (LE), 0xDD.
std::vector<uint8_t> Frame(uint8_t id, const std::vector<uint8_t>& payload) {
    std::vector<uint8_t> body;
    body.push_back(id);
    body.insert(body.end(), payload.begin(), payload.end());
    const uint16_t crc = Crc16(body.data(), body.size());
    const uint16_t len = uint16_t(body.size() + 2);
    std::vector<uint8_t> out = {0xFD, uint8_t(len & 0xFF), uint8_t((len >> 8) & 0x03)};
    out.insert(out.end(), body.begin(), body.end());
    out.push_back(uint8_t(crc & 0xFF));
    out.push_back(uint8_t(crc >> 8));
    out.push_back(0xDD);
    return out;
}

std::string Hex(const uint8_t* p, size_t n) {
    std::string s;
    char b[4];
    for (size_t i = 0; i < n; ++i) {
        snprintf(b, sizeof(b), "%02x", p[i]);
        if (i) s += ' ';
        s += b;
    }
    return s;
}

const char* Placement(int v) {
    switch (v) {
        case 0: return "disconnected";
        case 1: return "in ear";
        case 2: return "out of ear";
        case 3: return "in case";
        case 4: return "in closed case";
        default: return "?";
    }
}

const char* Noise(int v) {
    switch (v) {
        case 0: return "off";
        case 1: return "ANC";
        case 2: return "ambient";
        case 3: return "adaptive";
        default: return "?";
    }
}

void Describe(uint8_t id, const uint8_t* p, size_t n) {
    if (id == 97 && n >= 8) {
        printf("  EXTENDED STATUS  left %d%%  right %d%%  case %d%%  | left %s, right %s",
               p[2], p[3], p[7], Placement(p[6] >> 4), Placement(p[6] & 0x0F));
        if (n > 9) printf("  | EQ preset %d", p[9]);
        if (n > 10) printf("  | touch %s", (p[10] & 0x80) ? "enabled" : "locked");
        if (n > 12) printf("  | noise %s", Noise(p[12]));
        printf("\n");
    } else if (id == 96 && n >= 7) {
        printf("  STATUS  left %d%%  right %d%%  case %d%%  | left %s, right %s", p[1], p[2], p[6],
               Placement(p[5] >> 4), Placement(p[5] & 0x0F));
        if (n > 7) printf("  | charging: left %s, right %s, case %s", (p[7] & 0x10) ? "yes" : "no",
                          (p[7] & 0x04) ? "yes" : "no", (p[7] & 0x01) ? "yes" : "no");
        printf("\n");
    } else if (id == 119 && n >= 1) {
        printf("  NOISE CONTROL is now %s\n", Noise(p[0]));
    } else if (id == 105 && n >= 2) {
        // Custom EQ data: preset count P, band count B, (P-1) rows of B signed gains, then the custom row.
        const int presets = p[0], bands = p[1];
        printf("  EQ TABLE  %d presets x %d bands\n", presets, bands);
        size_t off = 2;
        for (int row = 0; row < presets && off + size_t(bands) <= n; ++row, off += size_t(bands)) {
            printf("    row %d%s:", row, row == presets - 1 ? " (custom)" : "");
            for (int b = 0; b < bands; ++b) printf(" %+d", int(int8_t(p[off + size_t(b)])));
            printf("\n");
        }
        if (off < n) printf("    (%zu more bytes)\n", n - off);
    }
}

// Samsung's own names ("Galaxy Buds3 Pro", or renamed like "Alex's Buds3 Pro") beat other brands' "Buds".
int SamsungScore(const std::wstring& lower) {
    static const wchar_t* kModels[] = {L"galaxy buds", L"buds3", L"buds2", L"buds fe", L"buds pro", L"buds live", L"buds+"};
    for (const wchar_t* m : kModels) {
        if (lower.find(m) != std::wstring::npos) return 1;
    }
    return 0;
}

// Picks the best match: connected beats not connected, then Samsung-looking names.
bool FindBuds(const std::wstring& want, BLUETOOTH_DEVICE_INFO* out) {
    BLUETOOTH_DEVICE_SEARCH_PARAMS search = {};
    search.dwSize = sizeof(search);
    search.fReturnAuthenticated = TRUE;
    search.fReturnRemembered = TRUE;
    search.fReturnConnected = TRUE;
    BLUETOOTH_DEVICE_INFO info = {};
    info.dwSize = sizeof(info);
    HBLUETOOTH_DEVICE_FIND find = BluetoothFindFirstDevice(&search, &info);
    if (!find) return false;
    int best = -1;
    std::wstring key = want;
    for (auto& c : key) c = towlower(c);
    do {
        std::wstring lower = info.szName;
        for (auto& c : lower) c = towlower(c);
        wprintf(L"paired: %ls  (%ls)\n", info.szName, info.fConnected ? L"connected" : L"not connected");
        if (lower.find(key) != std::wstring::npos) {
            const int score = (info.fConnected ? 2 : 0) + SamsungScore(lower);
            if (score > best) {
                best = score;
                *out = info;
            }
        }
        info.dwSize = sizeof(info);
    } while (BluetoothFindNextDevice(find, &info));
    BluetoothFindDeviceClose(find);
    return best >= 0;
}

// "132:01" or "144:80 0f 01" -> id and payload. Returns false on anything malformed.
bool ParseRaw(const std::wstring& text, uint8_t* id, std::vector<uint8_t>* payload) {
    const size_t colon = text.find(L':');
    if (colon == std::wstring::npos || colon == 0) return false;
    const int v = _wtoi(text.substr(0, colon).c_str());
    if (v <= 0 || v > 255) return false;
    *id = uint8_t(v);
    payload->clear();
    std::wstring hex;
    for (size_t i = colon + 1; i < text.size(); ++i) {
        if (iswxdigit(text[i])) hex += text[i];
        else if (text[i] != L' ' && text[i] != L',') return false;
    }
    if (hex.size() % 2 || hex.size() > 64) return false;
    for (size_t i = 0; i < hex.size(); i += 2) payload->push_back(uint8_t(wcstoul(hex.substr(i, 2).c_str(), nullptr, 16)));
    return true;
}

}  // namespace

int wmain(int argc, wchar_t** argv) {
    int seconds = 30;
    int noise = -1;
    std::wstring name = L"buds";
    bool eqTable = false;
    struct RawCommand {
        uint8_t id;
        std::vector<uint8_t> payload;
    };
    std::vector<RawCommand> raw;
    for (int i = 1; i < argc; ++i) {
        if (wcscmp(argv[i], L"--eq-table") == 0) eqTable = true;
    }
    for (int i = 1; i + 1 < argc; ++i) {
        if (wcscmp(argv[i], L"--raw") == 0) {
            RawCommand c{};
            if (!ParseRaw(argv[i + 1], &c.id, &c.payload)) {
                wprintf(L"bad --raw value \"%ls\" (use id:hex, e.g. 132:01)\n", argv[i + 1]);
                return 1;
            }
            raw.push_back(c);
            ++i;
        }
    }
    for (int i = 1; i + 1 < argc; ++i) {
        if (wcscmp(argv[i], L"--seconds") == 0) seconds = _wtoi(argv[++i]);
        else if (wcscmp(argv[i], L"--noise") == 0) noise = _wtoi(argv[++i]);
        else if (wcscmp(argv[i], L"--name") == 0) name = argv[++i];
    }

    BLUETOOTH_DEVICE_INFO dev = {};
    dev.dwSize = sizeof(dev);
    if (!FindBuds(name, &dev)) {
        wprintf(L"\nNo paired device with \"%ls\" in its name. Pair the buds with this PC first.\n", name.c_str());
        return 2;
    }
    wprintf(L"\nusing: %ls  %02X:%02X:%02X:%02X:%02X:%02X  (%ls)\n", dev.szName, dev.Address.rgBytes[5],
            dev.Address.rgBytes[4], dev.Address.rgBytes[3], dev.Address.rgBytes[2], dev.Address.rgBytes[1],
            dev.Address.rgBytes[0], dev.fConnected ? L"connected" : L"NOT connected to this PC");

    WSADATA wsa;
    if (WSAStartup(MAKEWORD(2, 2), &wsa) != 0) return 3;

    SOCKET s = INVALID_SOCKET;
    const GUID* services[] = {&kBudsService, &kSppService};
    const char* serviceNames[] = {"Galaxy Buds service", "standard serial (older Buds)"};
    for (int k = 0; k < 2 && s == INVALID_SOCKET; ++k) {
        SOCKET t = socket(AF_BTH, SOCK_STREAM, BTHPROTO_RFCOMM);
        if (t == INVALID_SOCKET) {
            printf("can't create a Bluetooth socket (error %d)\n", WSAGetLastError());
            return 4;
        }
        SOCKADDR_BTH addr = {};
        addr.addressFamily = AF_BTH;
        addr.btAddr = dev.Address.ullLong;
        addr.serviceClassId = *services[k];
        addr.port = 0;  // look the channel up by service class (SDP)
        printf("connecting to the %s...\n", serviceNames[k]);
        if (connect(t, reinterpret_cast<sockaddr*>(&addr), sizeof(addr)) == 0) {
            s = t;
            printf("CONNECTED\n\n");
        } else {
            const int err = WSAGetLastError();
            printf("  failed (error %d%s)\n", err,
                   err == WSAECONNREFUSED ? ": refused, is Galaxy Buds Client or another app holding it?"
                   : err == WSAETIMEDOUT || err == 10060 ? ": timed out, are the buds out of the case and connected to this PC?"
                   : err == WSAEADDRNOTAVAIL || err == 10049 ? ": the buds don't offer this service"
                   : "");
            closesocket(t);
        }
    }
    if (s == INVALID_SOCKET) {
        printf("\nRESULT: could not open the buds' control channel.\n");
        WSACleanup();
        return 5;
    }

    // A command goes out only after the buds' greeting (their first extended status), and after introducing
    // ourselves the way the phone app does ("manager info"), since buds may ignore commands before that.
    bool commandPending = (noise >= 0 && noise <= 2) || eqTable || !raw.empty();
    size_t rawNext = 0;
    ULONGLONG rawDue = 0;
    std::vector<uint8_t> lastExtended;
    bool commandSent = false;
    int noiseAfterSend = -1;
    const auto sendFrame = [&](const std::vector<uint8_t>& f, const char* what) {
        printf(">> sending: %s  [%s]\n", what, Hex(f.data(), f.size()).c_str());
        send(s, reinterpret_cast<const char*>(f.data()), int(f.size()), 0);
    };

    DWORD timeout = 1000;
    setsockopt(s, SOL_SOCKET, SO_RCVTIMEO, reinterpret_cast<const char*>(&timeout), sizeof(timeout));
    std::vector<uint8_t> buf;
    int frames = 0, badCrc = 0, battery = 0;
    const ULONGLONG end = GetTickCount64() + ULONGLONG(seconds) * 1000;
    printf("listening for %d s (put the buds in / out of the case, change noise control on the buds)...\n\n", seconds);
    while (GetTickCount64() < end) {
        if (rawDue && rawNext < raw.size() && GetTickCount64() >= rawDue) {
            char what[64];
            snprintf(what, sizeof(what), "raw message %u (%zu of %zu)", raw[rawNext].id, rawNext + 1, raw.size());
            sendFrame(Frame(raw[rawNext].id, raw[rawNext].payload), what);
            ++rawNext;
            rawDue = rawNext < raw.size() ? GetTickCount64() + 3000 : 0;
        }
        uint8_t tmp[1024];
        const int got = recv(s, reinterpret_cast<char*>(tmp), sizeof(tmp), 0);
        if (got == 0) {
            printf("the buds closed the connection\n");
            break;
        }
        if (got < 0) {
            if (WSAGetLastError() == WSAETIMEDOUT) continue;
            printf("receive failed (error %d)\n", WSAGetLastError());
            break;
        }
        buf.insert(buf.end(), tmp, tmp + got);
        for (;;) {
            size_t start = 0;
            while (start < buf.size() && buf[start] != 0xFD) ++start;
            if (start) buf.erase(buf.begin(), buf.begin() + start);
            if (buf.size() < 4) break;
            const size_t len = size_t(buf[1] | (buf[2] << 8)) & 0x3FF;
            const size_t total = 3 + len + 1;
            if (len < 3) { buf.erase(buf.begin()); continue; }
            if (buf.size() < total) break;
            if (buf[total - 1] != 0xDD) { buf.erase(buf.begin()); continue; }
            const uint8_t id = buf[3];
            const uint8_t* payload = buf.data() + 4;
            const size_t n = len - 3;
            const uint16_t crc = uint16_t(buf[3 + len - 2] | (buf[3 + len - 1] << 8));
            const bool ok = Crc16(buf.data() + 3, 1 + n) == crc;
            ++frames;
            if (!ok) ++badCrc;
            printf("msg %3u, %2zu bytes%s: %s\n", id, n, ok ? "" : " (BAD CRC)", Hex(payload, n).c_str());
            if (ok) {
                Describe(id, payload, n);
                if (id == 97) {
                    if (!lastExtended.empty()) {
                        std::string diff;
                        for (size_t k = 0; k < n || k < lastExtended.size(); ++k) {
                            const int was = k < lastExtended.size() ? lastExtended[k] : -1;
                            const int now = k < n ? payload[k] : -1;
                            if (was == now) continue;
                            char b[40];
                            snprintf(b, sizeof(b), "  [%zu] %02x -> %02x", k, was & 0xFF, now & 0xFF);
                            diff += b;
                        }
                        printf("  CHANGED since the last extended status:%s\n", diff.empty() ? " nothing" : diff.c_str());
                    }
                    lastExtended.assign(payload, payload + n);
                }
                if (id == 96 || id == 97) ++battery;
                if (commandSent && id == 119 && n >= 1) noiseAfterSend = payload[0];
                if (commandSent && id == 97 && n > 12) noiseAfterSend = payload[12];
            }
            buf.erase(buf.begin(), buf.begin() + total);
            if (ok && id == 97 && commandPending) {
                commandPending = false;
                Sleep(400);
                sendFrame(Frame(136, {1, 1, 34}), "manager info (hello)");
                Sleep(300);
                if (noise >= 0 && noise <= 2) {
                    char what[64];
                    snprintf(what, sizeof(what), "noise control = %s", Noise(noise));
                    sendFrame(Frame(120, {uint8_t(noise)}), what);
                    commandSent = true;
                }
                if (eqTable) sendFrame(Frame(105, {}), "read the EQ table (request only, changes nothing)");
                if (!raw.empty()) rawDue = GetTickCount64() + 1500;
            }
        }
    }
    closesocket(s);
    WSACleanup();
    printf("\nRESULT: %d messages (%d with a bad checksum), %d with battery for each bud and the case.\n", frames,
           badCrc, battery);
    if (commandSent) {
        printf(noiseAfterSend == noise ? "CONTROL WORKS: the buds now report noise control = %s.\n"
               : noiseAfterSend >= 0   ? "The buds still report noise control = %s (command not applied).\n"
                                       : "The buds didn't report a noise change after the command%s.\n",
               noiseAfterSend >= 0 ? Noise(noiseAfterSend) : "");
    }
    printf(battery ? "Feasible: per-bud battery can be read from this PC.\n"
                   : frames ? "Connected, but no status message arrived: try taking a bud out of the case.\n"
                            : "Connected, but the buds sent nothing.\n");
    return battery ? 0 : 6;
}
