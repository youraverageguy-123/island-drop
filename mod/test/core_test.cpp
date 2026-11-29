// Standalone harness for the Island Drop core block of the mod.
// run.mjs extracts the block between "==IslandDropCore begin/end==" into build/island_core.inc,
// compiles this file with Windhawk's clang, and drives it against a local relay.
#define WIN32_LEAN_AND_MEAN
#define NOMINMAX
#include <windows.h>
#include <winhttp.h>
#include <bcrypt.h>

#include <algorithm>
#include <atomic>
#include <climits>
#include <cctype>
#include <cstdint>
#include <cstdio>
#include <cstdlib>
#include <cstring>
#include <functional>
#include <mutex>
#include <string>
#include <string_view>
#include <thread>
#include <vector>
#include <cwchar>
#include <cwctype>

#include "build/island_core.inc"

using namespace IslandDropCore;

// Glue functions copied verbatim out of the mod's namespace IslandDrop by run.mjs.
namespace glue {
#include "build/glue.inc"
}

static std::string A(const wchar_t* w) { return ToUtf8(w); }

static bool LoadPair(const std::string& link, PairKeys* keys) {
    const size_t dot = link.find('.');
    if (dot == std::string::npos) return false;
    return DeriveKeys(link.substr(0, dot), link.substr(dot + 1), keys);
}

static bool OpenClient(const std::string& base, const PairKeys* keys, RelayClient* client) {
    Endpoint ep;
    if (!ParseEndpoint(FromUtf8(base), &ep)) {
        printf("bad url\n");
        return false;
    }
    return client->Open(ep, keys);
}

int wmain(int argc, wchar_t** argv) {
    if (argc < 2) {
        printf("usage: core_test vectors|qr|pair|recv|send|ws|decrypt-block|decrypt-meta ...\n");
        return 2;
    }
    const std::string cmd = A(argv[1]);

    if (cmd == "vectors" && argc >= 4) {
        // vectors <pairId> <secret>: prints token, hash, an encrypted block and an encrypted meta.
        PairKeys keys;
        if (!DeriveKeys(A(argv[2]), A(argv[3]), &keys)) return 1;
        printf("authToken %s\nauthHash %s\n", keys.authToken.c_str(), keys.authHash.c_str());
        Meta m;
        m.name = "caf\xC3\xA9 \"photo\".jpg";
        m.mime = "image/jpeg";
        m.size = 5;
        m.t = UnixMs();
        for (int i = 0; i < 8; ++i) m.noncePrefix[i] = uint8_t(i + 1);
        printf("meta %s\n", EncryptMeta(keys, m, "phone").c_str());
        uint8_t nonce[12];
        BlockNonce(m.noncePrefix, 0, nonce);
        const uint8_t aad = 1;
        Bytes ct;
        keys.aes.Encrypt(nonce, &aad, 1, reinterpret_cast<const uint8_t*>("hello"), 5, &ct);
        printf("block %s\n", B64u(ct).c_str());
        return 0;
    }

    if (cmd == "decrypt-meta" && argc >= 5) {
        // decrypt-meta <pairId> <secret> <meta> [nowMs]: decrypts as the PC (role "pc").
        PairKeys keys;
        if (!DeriveKeys(A(argv[2]), A(argv[3]), &keys)) return 1;
        Meta m;
        const int64_t now = argc >= 6 ? _wtoi64(argv[5]) : UnixMs();
        if (!DecryptMeta(keys, A(argv[4]), "pc", &m, now)) { printf("FAIL\n"); return 1; }
        printf("kind=%s name=%s mime=%s size=%llu prefix=%s t=%lld stale=%d\n", m.kind.c_str(), m.name.c_str(),
               m.mime.c_str(), static_cast<unsigned long long>(m.size), B64u(m.noncePrefix, 8).c_str(),
               static_cast<long long>(m.t), m.stale ? 1 : 0);
        return 0;
    }

    if (cmd == "signal-enc" && argc >= 6) {
        // signal-enc <pairId> <secret> <kind> <fieldsJson> [to] [nowMs]: prints the encrypted signal.
        PairKeys keys;
        if (!DeriveKeys(A(argv[2]), A(argv[3]), &keys)) return 1;
        const std::string to = argc >= 7 ? A(argv[6]) : "phone";
        const int64_t now = argc >= 8 ? _wtoi64(argv[7]) : UnixMs();
        const std::string out = EncryptSignal(keys, A(argv[4]), A(argv[5]), to.c_str(), now);
        if (out.empty()) { printf("FAIL\n"); return 1; }
        printf("%s\n", out.c_str());
        return 0;
    }

    if (cmd == "signal-clip" && argc >= 5) {
        // signal-clip <pairId> <secret> <text>: a clipboard-sync signal for the phone, or TOOLONG.
        PairKeys keys;
        if (!DeriveKeys(A(argv[2]), A(argv[3]), &keys)) return 1;
        const std::string fields = ClipboardSignalFields(A(argv[4]));
        if (fields.empty()) { printf("TOOLONG\n"); return 0; }
        printf("%s\n", EncryptSignal(keys, "clipboard", fields, "phone").c_str());
        return 0;
    }
    if (cmd == "signal-dec" && argc >= 5) {
        // signal-dec <pairId> <secret> <signal> [nowMs] [signal again...]: decrypts as the PC; a repeated
        // signal goes through SignalSeen like the mod does. Prints one line per signal.
        PairKeys keys;
        if (!DeriveKeys(A(argv[2]), A(argv[3]), &keys)) return 1;
        const int64_t now = argc >= 6 ? _wtoi64(argv[5]) : UnixMs();
        SignalSeen seen;
        int bad = 0;
        for (int i = 4; i < argc; i = (i == 4 ? 6 : i + 1)) {
            Json j;
            std::string kind, id;
            if (!DecryptSignal(keys, A(argv[i]), "pc", &j, &kind, &id, now)) { printf("FAIL\n"); ++bad; continue; }
            if (!seen.Add(id, now)) { printf("REPLAY\n"); continue; }
            const Json* charging = j.Get("charging");
            printf("kind=%s battery=%g charging=%d name=%s\n", kind.c_str(), j.Num("battery", -1),
                   charging && charging->type == Json::Type::Bool && charging->b ? 1 : 0, j.Str("name").c_str());
        }
        return bad ? 1 : 0;
    }

    if (cmd == "replay-list" && argc >= 3) {
        // replay-list <file>: exercises ReplayList (prune, cap, persistence, clear). Prints "ok" or the failure.
        const std::wstring file = argv[2];
        DeleteFileW(file.c_str());
        const int64_t now = UnixMs();
        const int64_t hour = 3600ll * 1000;
        auto prefix = [](uint32_t i, uint8_t* p) {
            memset(p, 0, 8);
            p[0] = 0xA5;
            for (int k = 0; k < 4; ++k) p[4 + k] = uint8_t(i >> (24 - 8 * k));
        };
        uint8_t p[8];
        ReplayList a;
        a.Load(file, now);
        if (a.Size() != 0) { printf("fresh list not empty\n"); return 1; }
        prefix(1, p);
        a.Add(p, now - 47 * hour, now - 47 * hour);   // seen 47 h ago: kept
        prefix(2, p);
        a.Add(p, now - 49 * hour, now - 49 * hour);   // seen 49 h ago: pruned on the next add
        prefix(3, p);
        a.Add(p, now + 5 * hour, now - 47 * hour);    // seen 47 h ago but t 5 h ahead: kept (t + 48 h)
        prefix(4, p);
        a.Add(p, now, now);
        prefix(4, p);
        a.Add(p, now, now);                           // duplicate: one entry
        if (a.Size() != 3) { printf("prune/dedupe: size %zu\n", a.Size()); return 1; }
        ReplayList b;
        b.Load(file, now + 2 * hour);                 // restart 2 h later: entry 1 (seen 49 h ago by then) expires
        prefix(1, p);
        const bool has1 = b.Contains(p);
        prefix(3, p);
        const bool has3 = b.Contains(p);
        prefix(4, p);
        const bool has4 = b.Contains(p);
        if (has1 || !has3 || !has4 || b.Size() != 2) { printf("reload: size %zu\n", b.Size()); return 1; }
        for (uint32_t i = 0; i < ReplayList::kMaxEntries + 100; ++i) {
            prefix(1000 + i, p);
            b.Add(p, now + i, now + i);
        }
        if (b.Size() != ReplayList::kMaxEntries) { printf("cap: size %zu\n", b.Size()); return 1; }
        ReplayList c;
        c.Load(file, now);
        prefix(1000, p);
        const bool oldestGone = !c.Contains(p);
        prefix(1000 + ReplayList::kMaxEntries + 99, p);
        if (c.Size() != ReplayList::kMaxEntries || !oldestGone || !c.Contains(p)) { printf("cap reload\n"); return 1; }
        c.Clear();
        ReplayList d;
        d.Load(file, now);
        if (d.Size() != 0 || GetFileAttributesW(file.c_str()) != INVALID_FILE_ATTRIBUTES) { printf("clear\n"); return 1; }
        printf("ok\n");
        return 0;
    }

    if (cmd == "decrypt-block" && argc >= 8) {
        // decrypt-block <pairId> <secret> <prefixB64> <index> <last 0|1> <cipherB64>
        PairKeys keys;
        if (!DeriveKeys(A(argv[2]), A(argv[3]), &keys)) return 1;
        Bytes prefix, ct, pt;
        UnB64u(A(argv[4]), &prefix);
        UnB64u(A(argv[7]), &ct);
        uint8_t nonce[12];
        BlockNonce(prefix.data(), uint32_t(_wtoi(argv[5])), nonce);
        const uint8_t aad = uint8_t(_wtoi(argv[6]));
        if (!keys.aes.Decrypt(nonce, &aad, 1, ct.data(), ct.size(), &pt)) { printf("FAIL\n"); return 1; }
        printf("%s\n", B64u(pt).c_str());
        return 0;
    }

    if (cmd == "qr" && argc >= 3) {
        QrCode q;
        if (!EncodeQr(A(argv[2]), &q)) { printf("FAIL\n"); return 1; }
        printf("%d\n", q.size);
        for (int y = 0; y < q.size; ++y) {
            for (int x = 0; x < q.size; ++x) putchar(q.Dark(x, y) ? '1' : '0');
            putchar('\n');
        }
        return 0;
    }

    if (cmd == "pair" && argc >= 3) {
        std::string pairId, secret;
        PairKeys keys;
        if (!NewPairing(&pairId, &secret) || !DeriveKeys(pairId, secret, &keys)) return 1;
        RelayClient c;
        if (!OpenClient(A(argv[2]), &keys, &c)) return 1;
        const DWORD st = c.Register();
        printf("%lu %s.%s\n", st, pairId.c_str(), secret.c_str());
        return st == 200 ? 0 : 1;
    }

    if (cmd == "recv" && argc >= 5) {
        // recv <base> <pair> <outdir> [stopAfterParts]: like the mod, resumes from an existing partial
        // file in <outdir> (complete 8 MiB parts are kept). With stopAfterParts it bails out after
        // writing that many parts in this run, leaving the partial file behind.
        // Like ReceiveOne, keeps a replay list (<outdir>\seen.txt, survives between runs): stale or
        // already-received messages are deleted from the relay and skipped; finished ones are added.
        PairKeys keys;
        RelayClient c;
        if (!LoadPair(A(argv[3]), &keys) || !OpenClient(A(argv[2]), &keys, &c)) return 1;
        const uint64_t stopAfter = argc >= 6 ? uint64_t(_wtoi(argv[5])) : 0;
        ReplayList seen;
        seen.Load(std::wstring(argv[4]) + L"\\seen.txt");
        std::vector<InboxItem> items;
        const DWORD st = c.Inbox("pc", &items);
        if (st != 200) { printf("inbox %lu\n", st); return 1; }
        for (const InboxItem& it : items) {
            Meta m;
            if (!DecryptMeta(keys, it.meta, "pc", &m)) { printf("meta FAIL %s\n", it.id.c_str()); continue; }
            if (m.stale || seen.Contains(m.noncePrefix)) {
                seen.Add(m.noncePrefix, m.t);
                const bool deleted = c.Delete(it.id);
                printf("skip %s %s deleted=%d\n", m.name.c_str(), m.stale ? "stale" : "replay", deleted ? 1 : 0);
                fflush(stdout);
                continue;
            }
            const std::wstring path = std::wstring(argv[4]) + L"\\" + FromUtf8(m.name);
            HANDLE f = CreateFileW(path.c_str(), GENERIC_WRITE, 0, nullptr, OPEN_ALWAYS, 0, nullptr);
            if (f == INVALID_HANDLE_VALUE) return 1;
            const uint64_t parts = BlockCount(m.size);
            LARGE_INTEGER have = {};
            GetFileSizeEx(f, &have);
            const uint64_t doneParts = std::min<uint64_t>(uint64_t(have.QuadPart) / kChunk, parts - 1);
            LARGE_INTEGER keep;
            keep.QuadPart = LONGLONG(doneParts * kChunk);
            SetFilePointerEx(f, keep, nullptr, FILE_BEGIN);
            SetEndOfFile(f);
            uint64_t written = 0, lastDone = 0;
            int waits = 0;
            const DWORD d = c.Download(it, m, [&](const uint8_t* p, size_t n) {
                if (stopAfter && written >= stopAfter) return false;
                DWORD w = 0;
                ++written;
                return WriteFile(f, p, DWORD(n), &w, nullptr) && w == n;
            }, [&](uint64_t done, uint64_t) { lastDone = done; }, [&](bool w) { if (w) ++waits; }, doneParts + 1);
            CloseHandle(f);
            if (d == 200) seen.Add(m.noncePrefix, m.t);
            printf("recv %s kind=%s size=%llu status=%lu resumedAt=%llu parts=%llu/%llu waits=%d\n", m.name.c_str(),
                   m.kind.c_str(), static_cast<unsigned long long>(m.size), d,
                   static_cast<unsigned long long>(doneParts + 1), static_cast<unsigned long long>(lastDone),
                   static_cast<unsigned long long>(parts), waits);
            fflush(stdout);
        }
        return 0;
    }
    if (cmd == "send" && argc >= 5) {
        PairKeys keys;
        RelayClient c;
        if (!LoadPair(A(argv[3]), &keys) || !OpenClient(A(argv[2]), &keys, &c)) return 1;
        HANDLE f = CreateFileW(argv[4], GENERIC_READ, FILE_SHARE_READ, nullptr, OPEN_EXISTING, 0, nullptr);
        if (f == INVALID_HANDLE_VALUE) return 1;
        LARGE_INTEGER size;
        GetFileSizeEx(f, &size);
        Meta m;
        std::wstring p = argv[4];
        m.name = ToUtf8(p.substr(p.find_last_of(L"\\/") + 1));
        m.size = uint64_t(size.QuadPart);
        int updates = 0;
        const std::string err = c.Send("phone", m, [&](uint64_t off, uint8_t* buf, size_t len) {
            LARGE_INTEGER li;
            li.QuadPart = LONGLONG(off);
            SetFilePointerEx(f, li, nullptr, FILE_BEGIN);
            DWORD got = 0;
            return ReadFile(f, buf, DWORD(len), &got, nullptr) && got == len;
        }, [&](uint64_t, uint64_t) { ++updates; }, nullptr);
        CloseHandle(f);
        printf("send %s progress-updates=%d\n", err.empty() ? "ok" : err.c_str(), updates);
        return err.empty() ? 0 : 1;
    }

    if (cmd == "ws" && argc >= 5) {
        // ws <base> <pair> <seconds>: prints every message, then aborts from another thread.
        PairKeys keys;
        RelayClient c;
        if (!LoadPair(A(argv[3]), &keys) || !OpenClient(A(argv[2]), &keys, &c)) return 1;
        WebSocketClient ws;
        if (!ws.Connect(c.http().session(), c.http().endpoint(), c.Base() + "/ws?for=pc", keys.authToken)) {
            printf("connect FAIL %lu\n", ws.LastStatus());
            return 1;
        }
        printf("connected\n");
        fflush(stdout);
        ws.SendText("ping");
        const int seconds = _wtoi(argv[4]);
        std::thread killer([&] { Sleep(DWORD(seconds) * 1000); ws.Abort(); });
        std::string msg;
        while (ws.ReceiveText(&msg)) {
            printf("msg %s\n", msg.c_str());
            fflush(stdout);
        }
        killer.join();
        printf("closed\n");
        return 0;
    }

    if (cmd == "safe-id" && argc >= 3) {
        // safe-id <b64url of the id bytes>
        Bytes raw;
        UnB64u(A(argv[2]), &raw);
        printf("%s\n", IsSafeId(std::string_view(reinterpret_cast<const char*>(raw.data()), raw.size())) ? "ok" : "bad");
        return 0;
    }

    if (cmd == "endpoint" && argc >= 3) {
        Endpoint ep;
        printf("%s\n", ParseEndpoint(argv[2], &ep) ? "ok" : "bad");
        return 0;
    }

    if (cmd == "sanitize" && argc >= 3) {
        // sanitize <b64url of a UTF-8 name> -> b64url of the UTF-8 result
        Bytes raw;
        UnB64u(A(argv[2]), &raw);
        const std::wstring out = glue::SanitizeName(FromUtf8(std::string(raw.begin(), raw.end())));
        printf("%s\n", B64u(reinterpret_cast<const uint8_t*>(ToUtf8(out).data()), ToUtf8(out).size()).c_str());
        return 0;
    }

    if (cmd == "motw" && argc >= 3) {
        glue::MarkFromInternet(argv[2]);
        printf("done\n");
        return 0;
    }

    if (cmd == "inbox" && argc >= 4) {
        // inbox <base> <pair>: prints the items the client accepts.
        PairKeys keys;
        RelayClient c;
        if (!LoadPair(A(argv[3]), &keys) || !OpenClient(A(argv[2]), &keys, &c)) return 1;
        std::vector<InboxItem> items;
        const DWORD st = c.Inbox("pc", &items);
        printf("inbox %lu count=%zu\n", st, items.size());
        for (const InboxItem& it : items) {
            printf("item %s size=%llu parts=%llu received=%llu\n", it.id.c_str(), static_cast<unsigned long long>(it.size),
                   static_cast<unsigned long long>(it.parts), static_cast<unsigned long long>(it.received));
        }
        return 0;
    }

    if (cmd == "recv-cancel" && argc >= 5) {
        // recv-cancel <base> <pair> <ms>: downloads the first item, Cancel() from another thread after <ms>.
        PairKeys keys;
        RelayClient c;
        if (!LoadPair(A(argv[3]), &keys) || !OpenClient(A(argv[2]), &keys, &c)) return 1;
        std::vector<InboxItem> items;
        if (c.Inbox("pc", &items) != 200 || items.empty()) { printf("inbox FAIL\n"); return 1; }
        Meta m;
        if (!DecryptMeta(keys, items[0].meta, "pc", &m)) { printf("meta FAIL\n"); return 1; }
        const DWORD ms = DWORD(_wtoi(argv[4]));
        std::thread killer([&] { Sleep(ms); c.http().Cancel(); });
        const ULONGLONG t0 = GetTickCount64();
        const DWORD d = c.Download(items[0], m, [](const uint8_t*, size_t) { return true; }, nullptr);
        const ULONGLONG elapsed = GetTickCount64() - t0;
        killer.join();
        printf("status=%lu elapsed=%llu\n", d, static_cast<unsigned long long>(elapsed));
        return 0;
    }

    if (cmd == "ws-stop" && argc >= 4) {
        // ws-stop <base> <pair>: after Stop(), Connect() must refuse (shutdown can't be undone by a racing connect).
        PairKeys keys;
        RelayClient c;
        if (!LoadPair(A(argv[3]), &keys) || !OpenClient(A(argv[2]), &keys, &c)) return 1;
        WebSocketClient ws;
        ws.Stop();
        const bool connected = ws.Connect(c.http().session(), c.http().endpoint(), c.Base() + "/ws?for=pc", keys.authToken);
        printf("%s\n", connected ? "connected" : "refused");
        return 0;
    }

    printf("bad command\n");
    return 2;
}
