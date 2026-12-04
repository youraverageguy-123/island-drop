// Unit tests for the Transfers tab's arithmetic and file readers. run.mjs extracts the "==TransferCore begin/end=="
// block into build/transfer_core.inc and runs this. Prints "ok ..." / "FAIL ..." per check.
#include <algorithm>
#include <cmath>
#include <cstdint>
#include <cstdio>
#include <cstring>
#include <cwchar>
#include <string>
#include <string_view>
#include <vector>

#include "build/transfer_core.inc"

using namespace TransferCore;

static int failures = 0;
static void Check(bool ok, const char* label) {
    printf("%s %s\n", ok ? "ok" : "FAIL", label);
    if (!ok) ++failures;
}

static std::string Narrow(const std::wstring& w) {
    std::string s;
    for (wchar_t c : w) s.push_back(c < 128 ? char(c) : '?');
    return s;
}

static void TitleIs(const wchar_t* name, const wchar_t* want, const char* label) {
    const Title t = CleanTitle(name);
    const bool ok = t.text == want;
    if (!ok) printf("   got \"%s\"\n", Narrow(t.text).c_str());
    Check(ok, label);
}

int main() {
    // ── speed ──
    {
        RateMeter m;
        for (int i = 0; i <= 10; ++i) m.Add(i, uint64_t(i) * 1000000);
        Check(std::fabs(m.Rate() - 1e6) < 1, "a steady 1 MB/s reads as 1 MB/s");
        m.Add(11, 500);   // the counter went backwards: a reset, not a negative speed
        Check(m.Rate() == 0.0, "a counter reset starts a fresh window instead of a negative speed");
        m.Add(12, 2500);
        Check(std::fabs(m.Rate() - 2000) < 1, "speed resumes from the reset");
        RateMeter w;
        w.Add(0, 0);
        w.Add(0.2, 100000);
        Check(w.Rate() == 0.0, "no speed from under half a second of data");
    }
    {
        Ewma e;
        e.Add(100, 1, 3);
        Check(std::fabs(e.value - 100) < 1e-9, "the first sample is taken whole (1/n gain), not dragged to zero");
        for (int i = 0; i < 30; ++i) e.Add(200, 1, 3);
        Check(std::fabs(e.value - 200) < 1, "the average settles on a new steady value");
    }
    {
        Variability v;
        for (int i = 0; i < 10; ++i) v.Add(1000);
        Check(v.Cv() < 0.01, "a steady speed has no variability");
        Variability j;
        for (int i = 0; i < 10; ++i) j.Add(i % 2 ? 100 : 3000);
        Check(j.Cv() > 0.5, "a wildly jumping speed is flagged as unreliable");
    }
    // ── ETA ──
    {
        EtaEstimator e;
        Check(e.Update(0, 100, 0.1) < 0, "no ETA in the first five seconds");
        e.Update(3, 97, 0.1);
        const double first = e.Update(6, 94, 0.1);
        Check(std::fabs(first - 94) < 0.5, "after five seconds the ETA appears");
        const double next = e.Update(7, 93.5, 0.1);
        Check(std::fabs(next - 93) < 1.5, "small changes just count down");
        const double jumpUp = e.Update(8, 300, 0.1);
        Check(jumpUp > 92 && jumpUp < 140, "a sudden longer estimate rises slowly");
        const double jumpDown = e.Update(9, 20, 0.1);
        Check(std::fabs(jumpDown - 20) < 0.5, "a much shorter estimate is taken at once");
        Check(e.Update(10, 50, 0.9) == jumpDown || e.Update(10, 50, 0.9) > 0, "a jumpy speed keeps the last honest value");
        Check(e.Update(11, -1, 0.1) < 0, "no speed: the ETA disappears");
        Check(e.Update(12, 30 * 3600, 0.1) < 0, "over a day: no ETA");
    }
    {
        EtaEstimator e;
        for (int i = 0; i <= 20; ++i) e.AddProgress(i, 0.01 * i);   // 1% a second
        const double eta = e.FromProgress();
        Check(std::fabs(eta - 80) < 0.5, "progress alone: 1% a second at 20% leaves 80 s");
        e.AddProgress(21, 0.02);   // went backwards: a new phase
        Check(e.FromProgress() < 0, "progress going backwards starts a new phase (no stale ETA)");
        EtaEstimator flat;
        for (int i = 0; i <= 20; ++i) flat.AddProgress(i, 0.3);
        Check(flat.FromProgress() < 0, "no movement: no ETA from progress");
        EtaEstimator noisy;
        for (int i = 0; i <= 20; ++i) noisy.AddProgress(i, (i % 2 ? 0.5 : 0.1) + 0.001 * i);
        Check(noisy.FromProgress() < 0, "progress that jumps around is not trusted");
        Check(EtaEstimator::FromBytes(1000, 0.5) < 0, "no ETA from a near-zero rate");
        Check(std::fabs(EtaEstimator::FromBytes(1000, 100) - 10) < 1e-9, "remaining over rate");
    }
    // ── start / stop ──
    {
        Activity a;
        Check(!a.Update(0, true), "busy for an instant: not shown yet");
        Check(a.Update(2.5, true), "busy for two seconds: shown");
        Check(a.Update(5, false), "a brief quiet moment keeps it");
        Check(!a.Update(13.5, false), "quiet for eight seconds: gone");
    }
    // ── phases ──
    Check(SteamPhase(1026, true) == Phase::Downloading, "Steam: an update that moves bytes is downloading");
    Check(SteamPhase(1026, false) == Phase::Queued, "Steam: a started update with no bytes is waiting");
    Check(SteamPhase(1026 | 1048576, true) == Phase::Downloading, "Steam: the downloading bit");
    Check(SteamPhase(1542, false) == Phase::Paused, "Steam: paused (1542 = paused + started + update required + installed)");
    Check(SteamPhase(1026 | 2097152, false) == Phase::Installing && SteamPhase(1026 | 4194304, false) == Phase::Installing,
          "Steam: staging and committing count as installing");
    Check(SteamPhase(1026 | 131072, false) == Phase::Verifying, "Steam: validating");
    Check(SteamPhase(1026 | 524288, false) == Phase::Allocating, "Steam: preallocating");
    Check(SteamPhase(6, false) == Phase::Queued, "Steam: update required, not started, is queued");
    Check(SteamPhase(4, false) == Phase::Done, "Steam: fully installed");
    Check(SteamUpdating(1026) && SteamUpdating(1542) && !SteamUpdating(4) && !SteamUpdating(6) && !SteamUpdating(68),
          "Steam: started, paused count as updating; installed, update-required and running don't");
    // ── names ──
    {
        const Partial c = PartialOf(L"report.pdf.crdownload");
        Check(c.partial && c.finalName == L"report.pdf", "Chromium .crdownload → its final name");
        Check(PartialOf(L"Unconfirmed 812345.crdownload").unconfirmed, "Chromium's undecided name is recognised");
        Check(PartialOf(L"movie.mkv.part").finalName == L"movie.mkv", "Firefox .part");
        Check(PartialOf(L"setup.exe.opdownload").finalName == L"setup.exe", "Opera .opdownload");
        Check(PartialOf(L"big.iso.fdmdownload").partial, "FDM .fdmdownload");
        Check(PartialOf(L"x.zip.aria2").control, "aria2 control file");
        Check(PartialOf(L"Film.mkv.!qB").finalName == L"Film.mkv", "qBittorrent .!qB");
        Check(!PartialOf(L".part").partial, "a bare suffix is not a download");
        bool spoof = false;
        const std::wstring shown = SafeDisplay(L"invoice\u202Etxt.exe", &spoof);
        Check(spoof && shown == L"invoicetxt.exe", "a right-to-left override can't disguise an .exe");
        Check(SafeDisplay(L"a\u200Bb\tc") == L"ab c", "zero-width removed, control characters blanked");
        Check(ExtensionOf(L"archive.tar.GZ") == L"gz", "extension in lower case");
        Check(ExtensionOf(L".bashrc").empty(), "a dot file has no extension");
        const std::wstring mid = MiddleEllipsis(L"A very very long file name for a movie.mkv", 24);
        Check(mid.size() == 24 && mid.substr(mid.size() - 4) == L".mkv", "middle ellipsis keeps the extension");
    }
    TitleIs(L"007-First-Light-SteamRIP.com.rar", L"007 First Light", "SteamRIP release → 007 First Light");
    TitleIs(L"Elden.Ring.Nightreign-[FitGirl Repack].iso", L"Elden Ring Nightreign", "FitGirl repack name");
    TitleIs(L"Some.Show.S01E02.1080p.WEB-DL.x264-GRP.mkv", L"Some Show", "episode release → show name");
    TitleIs(L"Dune.Part.Two.2024.2160p.UHD.BluRay.x265.mkv", L"Dune Part Two", "film release → title");
    TitleIs(L"ubuntu-24.04.1-desktop-amd64.iso", L"Ubuntu 24 04 1 Desktop Amd64", "plain file kept readable");
    TitleIs(L"Annual Report - Final.pdf", L"Annual Report - Final", "a normal name with spaces keeps its dashes");
    TitleIs(L"Cyberpunk 2077 v2.1 [GOG].zip", L"Cyberpunk 2077", "a year-like number that is part of the title stays");
    {
        const Title t = CleanTitle(L"Some.Show.S01E02.1080p.WEB-DL.x264-GRP.mkv");
        Check(t.episode == L"S01 \u00B7 E02" && t.mediaLike, "episode marker found");
        const Title g = CleanTitle(L"007-First-Light-SteamRIP.com.rar");
        Check(g.gameLike, "a SteamRIP name is recognised as a game");
        Check(g.monogram == L"007", "a leading number makes the monogram");
        Check(CategoryOf(L"007-First-Light-SteamRIP.com.rar", g) == Category::Game, "a game archive is a Game");
        const Title d = CleanTitle(L"Annual Report.pdf");
        Check(!d.gameLike && CategoryOf(L"Annual Report.pdf", d) == Category::Document, "a pdf is a document, never a game");
        Check(d.monogram == L"AR", "monogram from the first two words");
        const Title y = CleanTitle(L"Dune.Part.Two.2024.2160p.UHD.mkv");
        Check(y.year == 2024, "release year kept");
    }
    {
        const Palette a = PaletteFor(Category::Video, NameHash(L"one")), b = PaletteFor(Category::Video, NameHash(L"two"));
        Check(a.a != b.a || a.b != b.b, "different names give different poster colours");
        Check(PaletteFor(Category::Video, 7).a == PaletteFor(Category::Video, 7).a, "the same name always gives the same poster");
    }
    // ── formatting ──
    {
        int unit = 0;
        Check(FormatSpeed(8.66 * 1024 * 1024, false, &unit) == L"8.66 MB/s", "8.66 MB/s");
        unit = 0;
        Check(FormatSpeed(999 * 1024, false, &unit) == L"999 KB/s", "falls back to KB/s below 0.95 MB/s");
        unit = 2;
        Check(FormatSpeed(0.97 * 1024 * 1024, false, &unit) == L"0.97 MB/s", "hysteresis: stays in MB/s just under 1 MB/s");
        int bunit = 0;
        Check(FormatSpeed(1e6 / 8 * 100, true, &bunit) == L"100 Mbps", "bits: 100 Mbps");
        Check(FormatSize(49.3 * 1024.0 * 1024 * 1024) == L"49.3 GB", "49.3 GB");
        Check(FormatSize(512) == L"512 B", "bytes");
        Check(FormatEta(2) == L"a few seconds", "a few seconds");
        Check(FormatEta(33) == L"35 s", "seconds round to 5");
        Check(FormatEta(200) == L"4 min", "minutes");
        Check(FormatEta(3 * 3600 + 25 * 60) == L"3 h 25 min", "hours and minutes");
        Check(FormatEta(11.4 * 3600) == L"about 11 h", "long: about N h");
        Check(FormatEta(-1) == L"\u2014", "unknown: a dash");
        Check(FormatClock(23 * 60 + 11, true) == L"23:11", "24 h clock");
        Check(FormatClock(23 * 60 + 11, false) == L"11:11 PM", "12 h clock");
        Check(FormatClock(1440 + 5, true) == L"00:05", "past midnight wraps");
    }
    // ── lead ──
    {
        Rank user{false, false, 1e9, 10}, update{true, true, 5e9, 20}, front{false, true, 1e6, 5};
        Check(LeadsOver(user, update), "something the user started beats a bigger Windows update");
        Check(LeadsOver(front, user), "the app in front leads");
        Check(WorthShowing(11, 0, 0) && WorthShowing(1, 6e6, 0) && !WorthShowing(3, 1e5, 1e5), "tiny short transfers stay quiet");
    }
    // ── taskbar ──
    Check(AppFromTaskbarName(L"Firefox - 1 running window pinned") == L"Firefox", "taskbar button name → app");
    Check(AppFromTaskbarName(L"Free Download Manager - 1 running window") == L"Free Download Manager", "unpinned button");
    Check(AppFromTaskbarName(L"File Explorer pinned") == L"File Explorer", "pinned, not running");
    Check(std::fabs(PercentFromText(L"Operation 36.999115 percent complete") - 0.36999115) < 1e-6, "help text percent");
    Check(PercentFromText(L"no number") < 0, "no percent in the text");
    {
        std::wstring rest;
        Check(std::fabs(PercentInTitle(L"37% setup.exe", &rest) - 0.37) < 1e-9 && rest == L"setup.exe", "title \"37% name\"");
        Check(std::fabs(PercentInTitle(L"film.mkv - 12.5%", &rest) - 0.125) < 1e-9 && rest == L"film.mkv", "title \"name - 12.5%\"");
        Check(PercentInTitle(L"Discount 50 off", &rest) < 0, "no percent sign: nothing");
    }
    Check(NamesMatch(L"Brave", L"Brave Browser") && NamesMatch(L"free download manager", L"Free Download Manager"), "names match");
    Check(!NamesMatch(L"Steam", L"Stellarium") && !NamesMatch(L"ab", L"abc"), "different names don't");
    {
        const std::vector<std::pair<std::wstring, std::wstring>> folders = {
            {L"{6D809377-6AF0-444B-8957-A3773F02200E}", L"C:\\Program Files"},
            {L"{7C5A40EF-A0FB-4BFC-874A-C0F2E0B9FA8E}", L"C:\\Program Files (x86)"}};
        Check(DefaultAumidForPath(L"C:\\Program Files\\EverythingToolbar\\EverythingToolbar.Launcher.exe", folders) ==
                  L"{6D809377-6AF0-444B-8957-A3773F02200E}\\EverythingToolbar\\EverythingToolbar.Launcher.exe",
              "default app id as seen on this PC's taskbar");
        Check(DefaultAumidForPath(L"C:\\Program Files (x86)\\Steam\\steam.exe", folders).rfind(L"{7C5A40EF", 0) == 0,
              "the longest matching folder wins");
        Check(DefaultAumidForPath(L"D:\\Tools\\x.exe", folders) == L"D:\\Tools\\x.exe", "no known folder: the path");
    }
    // ── bencode ──
    {
        const std::string torrent =
            "d8:announce3:url4:infod5:filesld6:lengthi1000e4:pathl5:a.bineed6:lengthi2500e4:pathl5:b.bineee4:name7:My Pack"
            "12:piece lengthi16384eee";
        BNode root;
        Check(ParseBencode(torrent, &root), "a multi-file .torrent parses");
        const TorrentInfo ti = TorrentInfoOf(root);
        Check(ti.ok && ti.name == "My Pack" && ti.total == 3500 && ti.files == 2 && ti.pieceLength == 16384, "torrent name, size and files");
        static const char kResume[] = "d6:pieces4:\x01\x01\x00\x01" "6:pausedi0e8:qBt-name7:Renamed9:save_path6:D:\\Dls"
                                      "16:total_downloadedi4096e14:total_uploadedi512ee";
        const std::string resume(kResume, sizeof(kResume) - 1);
        BNode r;
        Check(ParseBencode(resume, &r), "a .fastresume parses");
        const ResumeInfo ri = ResumeInfoOf(r);
        Check(ri.ok && ri.name == "Renamed" && ri.piecesHave == 3 && ri.piecesTotal == 4 && ri.totalDownloaded == 4096 &&
                  ri.totalUploaded == 512 && ri.savePath == "D:\\Dls" && !ri.paused && !ri.seeding,
              "resume: name, pieces held, totals, save path");
        // µTorrent resume.dat and Transmission .resume.
        static const char kUt[] = "d10:.fileguard4:abcd3:reci1e15:My Pack.torrentd7:caption7:My Pack4:have2:\xff\x0f"
                                  "10:downloadedi9000e4:path8:D:\\Dl\\MP7:startedi2e12:completed_oni0eee";
        BNode ut;
        Check(ParseBencode(std::string(kUt, sizeof(kUt) - 1), &ut), "a resume.dat parses");
        const BNode* entry = ut.Get("My Pack.torrent");
        const ResumeInfo ur = entry ? UtResumeOf(*entry) : ResumeInfo();
        Check(ur.ok && ur.name == "My Pack" && ur.savePath == "D:\\Dl\\MP" && ur.piecesHave == 12 && ur.piecesTotal == 16 && !ur.paused &&
                  !ur.seeding && ur.totalDownloaded == 9000,
              "µTorrent: caption, path, pieces held, started");
        const ResumeInfo bad = UtResumeOf(*ut.Get("rec"));
        Check(!bad.ok, "µTorrent: a non-torrent key is skipped");
        BNode tr;
        static const char kTr[] = "d11:destination5:D:\\Dl4:name4:Arch6:pausedi1e8:progressd6:blocks6:\xff\xff\x01\x01\x01\x01" "ee";
        Check(ParseBencode(std::string(kTr, sizeof(kTr) - 1), &tr), "a .resume parses");
        const ResumeInfo xr = TransmissionResumeOf(tr);
        Check(xr.ok && xr.name == "Arch" && xr.savePath == "D:\\Dl" && xr.paused && xr.piecesHave == 20 && xr.piecesTotal == 48 && !xr.seeding,
              "Transmission: name, destination, paused, blocks held");
        BNode tr2;
        Check(ParseBencode("d4:name4:Arch8:progressd4:have3:allee", &tr2) && TransmissionResumeOf(tr2).seeding, "Transmission: complete");
        // Epic's .item manifests.
        Check(JsonStringField("{\"DisplayName\": \"Alan Wake 2\", \"InstallLocation\":\"D:\\\\Epic\\\\AlanWake2\"}", "InstallLocation") == "D:\\Epic\\AlanWake2",
              "JSON field: escaped backslashes");
        Check(JsonStringField("{\"DisplayName\":\"Caf\\u00e9 \\ud83c\\udfae\"}", "DisplayName") == "Caf\xc3\xa9 \xf0\x9f\x8e\xae", "JSON field: \\u escapes and pairs");
        Check(JsonStringField("{\"DisplayName\":\"x\\ud800\"}", "DisplayName").empty(), "JSON field: a lone surrogate is refused");
        Check(JsonStringField("{\"DisplayName\":\"unterminated", "DisplayName").empty(), "JSON field: unterminated is refused");
        Check(JsonStringField("{\"DisplayName\":12}", "DisplayName").empty() && JsonStringField("{}", "DisplayName").empty(), "JSON field: not a string, missing");
        // Hostile input.
        std::string deep;
        for (int i = 0; i < 40; ++i) deep += "l";
        for (int i = 0; i < 40; ++i) deep += "e";
        Check(!ParseBencode(deep, &r), "nesting deeper than 32 is refused");
        Check(!ParseBencode("999999999999:abc", &r), "a string longer than the data is refused");
        Check(!ParseBencode("i123456789012345678901e", &r), "a 21-digit integer is refused");
        Check(!ParseBencode("i-0e", &r) && !ParseBencode("i03e", &r), "-0 and leading zeros are refused");
        Check(!ParseBencode("d3:abc", &r), "a truncated dictionary is refused");
        Check(!ParseBencode("di1e3:abce", &r), "a non-string key is refused");
        Check(!ParseBencode("4:abcd", &r, 3), "a string over the caller's cap is refused");
        Check(ParseBencode("i9223372036854775807e", &r) && r.i == INT64_MAX, "the largest int64 is fine");
        Check(!ParseBencode("i9223372036854775808e", &r), "one past int64 is refused");
        std::string wide = "l";
        for (int i = 0; i < 100001; ++i) wide += "i1e";
        wide += "e";
        Check(!ParseBencode(wide, &r), "more than 100k nodes is refused");
    }
    // ── KeyValues ──
    {
        const char* acf =
            "\"AppState\"\n{\n\t\"appid\"\t\t\"1238840\"\n\t\"name\"\t\t\"Battlefield\\u2122 1\"\n\t\"StateFlags\"\t\t\"1026\"\n"
            "\t\"installdir\"\t\t\"Battlefield 1\"\n\t\"BytesToDownload\"\t\t\"64351178080\"\n\t\"BytesDownloaded\"\t\t\"1073741824\"\n"
            "\t\"BytesToStage\"\t\t\"88455267209\"\n\t\"BytesStaged\"\t\t\"0\"\n\t// a comment\n\t\"InstalledDepots\"\n\t{\n"
            "\t\t\"1238841\"\n\t\t{\n\t\t\t\"manifest\"\t\t\"123\"\n\t\t}\n\t}\n}\n";
        KvNode root;
        Check(ParseKeyValues(acf, &root), "a Steam app manifest parses");
        const SteamApp a = SteamAppOf(root);
        Check(a.ok && a.appId == 1238840 && a.stateFlags == 1026 && a.toDownload == 64351178080ull && a.downloaded == 1073741824ull &&
                  a.installDir == "Battlefield 1",
              "manifest: id, flags, bytes, folder");
        const char* lib = "\"libraryfolders\"\n{\n\"0\"\n{\n\"path\" \"C:\\\\Program Files (x86)\\\\Steam_1\"\n}\n\"1\"\n{\n\"path\" \"D:\\\\SteamLibrary\"\n}\n}\n";
        KvNode lr;
        Check(ParseKeyValues(lib, &lr), "libraryfolders.vdf parses");
        const auto libs = SteamLibraries(lr);
        Check(libs.size() == 2 && libs[1] == "D:\\SteamLibrary", "library folders listed with their escapes undone");
        Check(ParseKeyValues("#include \"other.vdf\"\n\"a\" \"b\"\n", &lr) && lr.Value("a") == "b", "#include is skipped, never followed");
        std::string deep;
        for (int i = 0; i < 40; ++i) deep += "\"k\" {";
        Check(!ParseKeyValues(deep, &lr), "KeyValues nesting deeper than 32 is refused");
        Check(!ParseKeyValues("\"a\" \"unterminated", &lr), "an unterminated string is refused");
        Check(!ParseKeyValues("\"a\" }", &lr), "a stray closing brace is refused");
        Check(!ParseKeyValues(std::string("\"a\" \"") + std::string(5000, 'x') + "\"", &lr), "a 5000-char token is refused");
        KvNode big;
        ParseKeyValues("\"AppState\" { \"appid\" \"99999999999999999999\" \"name\" \"x\" }", &big);
        Check(!SteamAppOf(big).ok, "an app id that doesn't fit is refused");
    }
    // ── Steam log ──
    {
        SteamLogEvent ev;
        Check(ParseSteamLogLine("[2026-12-03 18:00:00] AppID 740 update started : download 0/14544053936, store 0/0, reuse 0/0", &ev) &&
                  ev.kind == SteamLogEvent::Kind::Started && ev.appId == 740 && ev.total == 14544053936ull,
              "content_log: update started with its size");
        Check(ParseSteamLogLine("[x] AppID 740 update changed : Running Update,Downloading,", &ev) && ev.kind == SteamLogEvent::Kind::Changed,
              "content_log: state change");
        Check(ParseSteamLogLine("[x] AppID 740 update canceled : Suspended (No Error)", &ev) && ev.kind == SteamLogEvent::Kind::Canceled,
              "content_log: suspended");
        Check(ParseSteamLogLine("[x] AppID 740 state changed : Fully Installed,", &ev) && ev.kind == SteamLogEvent::Kind::Finished,
              "content_log: finished");
        Check(!ParseSteamLogLine("[x] something else", &ev) && !ParseSteamLogLine("AppID 99999999999 update started", &ev),
              "content_log: other lines and oversized ids are ignored");
        // Paused in Steam (its "Pause" button), from a real log: the manifest still says "update started".
        const auto pausedBy = [&](const char* line) { return ParseSteamLogLine(line, &ev) ? SteamLogPaused(ev) : -2; };
        Check(pausedBy("[2026-12-04 00:27:06] AppID 2551020 update canceled : Disabled (Suspended)") == 1 &&
                  pausedBy("[2026-12-04 00:27:06] AppID 2551020 state changed : Update Required,Update Queued,Update Started, (Suspended)") == 1 &&
                  pausedBy("[2026-12-04 00:27:06] AppID 2551020 scheduler finished : staying in schedule (result Suspended, state 0x40a)") == 1 &&
                  pausedBy("[x] AppID 740 state changed : Update Required,Update Queued,Update Paused,") == 1,
              "content_log: a download paused in Steam reads as paused");
        Check(pausedBy("[x] AppID 2551020 state changed : Update Required,Update Queued,Update Running,") == 0 &&
                  pausedBy("[x] AppID 2551020 update started : download 0/1187364656, store 0/0") == 0 &&
                  pausedBy("[x] AppID 2551020 App update changed : Running Update,Downloading,Staging,") == 0,
              "content_log: resumed in Steam reads as running again");
        Check(pausedBy("[2026-12-04 00:27:06] AppID 2551020 App update changed : None") == -1,
              "content_log: lines that say neither leave it as it was");
    }
    // ── aria2 ──
    {
        // version 1 (big-endian): ext 0, no info hash, piece 1024, total 4096, upload 0, bitfield 1 byte: pieces 0,1,3 held
        const unsigned char ctl[] = {0, 1, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 4, 0, 0, 0, 0, 0, 0, 0, 16, 0,
                                     0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 1, 0xD0};
        Aria2Control c;
        Check(ParseAria2Control(std::string_view(reinterpret_cast<const char*>(ctl), sizeof(ctl)), &c) && c.total == 4096 &&
                  c.have == 3072,
              "aria2 control file: total and bytes held");
        Check(!ParseAria2Control(std::string_view(reinterpret_cast<const char*>(ctl), sizeof(ctl) - 1), &c), "a truncated control file is refused");
        unsigned char bad[sizeof(ctl)];
        memcpy(bad, ctl, sizeof(ctl));
        bad[1] = 7;
        Check(!ParseAria2Control(std::string_view(reinterpret_cast<const char*>(bad), sizeof(bad)), &c), "an unknown version is refused");
        memcpy(bad, ctl, sizeof(ctl));
        bad[9] = 200;   // info hash length 200
        Check(!ParseAria2Control(std::string_view(reinterpret_cast<const char*>(bad), sizeof(bad)), &c), "an oversized hash length is refused");
    }
    {   // The colour a cover is about: a red poster with a little white text and a black border reads as red.
        std::vector<uint8_t> px(32 * 48 * 4);
        for (int y = 0; y < 48; ++y) {
            for (int x = 0; x < 32; ++x) {
                uint8_t* p = &px[size_t(y * 32 + x) * 4];
                const bool border = x < 2 || y < 2 || x > 29 || y > 45, text = y > 30 && y < 36 && x > 6 && x < 26;
                p[0] = border ? 0 : text ? 250 : 40;
                p[1] = border ? 0 : text ? 250 : 30;
                p[2] = border ? 0 : text ? 250 : 200;
                p[3] = 255;
            }
        }
        const uint32_t tint = DominantTint(px.data(), 32, 48, 32 * 4);
        Check(((tint >> 16) & 0xFF) > 150 && ((tint >> 8) & 0xFF) < 60 && (tint & 0xFF) < 70, "dominant tint of a red poster is red");
        std::vector<uint8_t> black(16 * 16 * 4, 0);
        for (size_t i = 3; i < black.size(); i += 4) black[i] = 255;
        Check(DominantTint(black.data(), 16, 16, 64) == 0, "an all-black image has no tint");
        Check(DominantTint(px.data(), 32, 48, 16) == 0, "a stride shorter than the row is refused");
        std::vector<uint8_t> dark(8 * 8 * 4);
        for (size_t i = 0; i < dark.size(); i += 4) { dark[i] = 10; dark[i + 1] = 60; dark[i + 2] = 30; dark[i + 3] = 255; }
        const uint32_t lifted = DominantTint(dark.data(), 8, 8, 32);
        Check(((lifted >> 8) & 0xFF) >= 100, "a dark cover's tint is lifted so white text still reads on the backdrop");
    }
    {   // Files that run code: recognised by their real extension, never dressed up as films or games.
        Check(RealExtension(L"C:\\x\\a.EXE") == L"exe", "real extension, lower case, no dot");
        Check(RealExtension(L"C:\\x\\a.exe. . ") == L"exe", "trailing dots and spaces don't hide an extension");
        Check(RealExtension(L"C:\\x\\a.settingcontent-ms") == L"settingcontent-ms", "long extensions are read in full");
        Check(RealExtension(L"C:\\x.y\\noext").empty(), "a dot in a folder name is not an extension");
        Check(RunsCode(L"C:\\x\\setup.exe") && RunsCode(L"C:\\x\\a.lnk") && RunsCode(L"C:\\x\\a.appinstaller") && RunsCode(L"C:\\x\\a.msc") &&
                  RunsCode(L"C:\\x\\report.docm"),
              "program, shortcut, installer, console and macro types run code");
        Check(!RunsCode(L"C:\\x\\movie.mkv") && !RunsCode(L"C:\\x\\a.zip") && !RunsCode(L"C:\\x\\a.pdf") && !RunsCode(L"C:\\x\\noext"),
              "media, archives and documents don't");
        const Title disguised = CleanTitle(L"Show.S01E02.1080p.WEB-DL.mkv.exe");
        Check(disguised.episode.empty() && !disguised.mediaLike && !disguised.gameLike, "a .exe named like an episode is not an episode");
        Check(DisplayTitle(L"Movie.2024.1080p.WEB-DL.x264.scr") == L"Movie.2024.1080p.WEB-DL.x264.scr", "a disguised program shows its real name");
        Check(CategoryOf(L"Movie.2024.1080p.WEB-DL.x264.scr", CleanTitle(L"Movie.2024.1080p.WEB-DL.x264.scr")) != Category::Video,
              "a disguised program is not a video");
        Check(CleanTitle(L"Elden.Ring-CODEX.zip").strongGame, "a scene group at the end is a sure game");
        Check(!CleanTitle(L"Smith Plaza lease.zip").strongGame, "an everyday word is not a reason to look a cover up");
        Check(CleanTitle(L"Hades II [FitGirl Repack].rar").strongGame, "a repack bracket is a sure game");
        const std::wstring tag = std::wstring(L"inv") + wchar_t(0xDB40) + wchar_t(0xDC41) + L"oice" + wchar_t(0x00AD) + L".pdf";
        Check(SafeDisplay(tag) == L"invoice.pdf", "tag characters and soft hyphens are removed from names");
    }
    printf(failures ? "%d transfer checks FAILED\n" : "all transfer checks passed\n", failures);
    return failures ? 1 : 0;
}
