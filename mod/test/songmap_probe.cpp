// Runs the Song Map on every cached lyrics file (the island's own lyrics cache) and prints what it finds:
//   node songmap_probe.mjs [dir]
// Tells how many real songs get a map, and shows each one's parts, to tune MusicSense::BuildMap on real lyrics.
#include <algorithm>
#include <cmath>
#include <cstdint>
#include <cstdio>
#include <functional>
#include <cwctype>
#include <filesystem>
#include <fstream>
#include <sstream>
#include <string>
#include <vector>
#include <windows.h>

struct LyricsLine {
    int64_t timeMs = -1;
    std::wstring text;
    int64_t endMs = -1;
};

#include "build/musicsense.inc"

static std::wstring Widen(const std::string& s) {
    if (s.empty()) return {};
    const int n = MultiByteToWideChar(CP_UTF8, 0, s.data(), int(s.size()), nullptr, 0);
    std::wstring w(size_t(n), L'\0');
    MultiByteToWideChar(CP_UTF8, 0, s.data(), int(s.size()), w.data(), n);
    return w;
}

static const char* Name(MusicSense::Part p) {
    switch (p) {
        case MusicSense::Part::Intro: return "Intro";
        case MusicSense::Part::Verse: return "Verse";
        case MusicSense::Part::Chorus: return "CHORUS";
        case MusicSense::Part::Bridge: return "Bridge";
        case MusicSense::Part::Break: return "break";
        case MusicSense::Part::Outro: return "Outro";
    }
    return "?";
}

int main(int argc, char** argv) {
    SetConsoleOutputCP(CP_UTF8);
    const std::string dir = argc > 1 ? argv[1] : "C:/ProgramData/Windhawk/Engine/ModsWritable/mod-storage/local@dynamic-island-for-windows-fork/lyrics";
    const bool verbose = argc > 2;
    int synced = 0, mapped = 0;
    for (const auto& e : std::filesystem::directory_iterator(dir)) {
        if (e.path().extension() != ".lrc") continue;
        std::ifstream f(e.path(), std::ios::binary);
        std::string line, title, artist;
        bool body = false, isSynced = false;
        int64_t dur = 0;
        std::vector<LyricsLine> lines;
        while (std::getline(f, line)) {
            if (!line.empty() && line.back() == '\r') line.pop_back();
            if (!body) {
                if (line == "---") body = true;
                else if (line.rfind("title=", 0) == 0) title = line.substr(6);
                else if (line.rfind("artist=", 0) == 0) artist = line.substr(7);
                else if (line == "synced=1") isSynced = true;
                else if (line.rfind("dur=", 0) == 0) dur = std::atoll(line.c_str() + 4) * 1000;
                continue;
            }
            std::vector<std::string> cols;
            std::stringstream ss(line);
            std::string c;
            while (std::getline(ss, c, '\t')) cols.push_back(c);
            if (cols.size() < 2) continue;
            LyricsLine l;
            l.timeMs = std::atoll(cols[0].c_str());
            l.endMs = std::atoll(cols[1].c_str());
            l.text = Widen(cols.back());
            if (cols.size() < 3) l.text.clear();
            lines.push_back(std::move(l));
        }
        if (!isSynced || lines.empty()) continue;
        ++synced;
        const auto map = MusicSense::BuildMap(lines, dur, Widen(title));
        int ch = 0;
        for (const auto& s : map) ch += s.part == MusicSense::Part::Chorus;
        if (!map.empty()) ++mapped;
        std::printf("%-3s %2d choruses  %s - %s\n", map.empty() ? "--" : "MAP", ch, artist.c_str(), title.c_str());
        if (verbose && (argc < 4 || title.find(argv[3]) != std::string::npos)) {
            for (const auto& s : map) {
                std::printf("      %3lld-%3llds %s\n", (long long)(s.startMs / 1000), (long long)(s.endMs / 1000), Name(s.part));
            }
        }
    }
    std::printf("\n%d of %d synced songs get a Song Map\n", mapped, synced);
}
