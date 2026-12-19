// Tests for the NetEase lyrics parsers (run with node netease.mjs). Samples are made up.
#include <windows.h>
#include <algorithm>
#include <cstdint>
#include <cstdio>
#include <cstring>
#include <fstream>
#include <random>
#include <sstream>
#include <string>
#include <vector>

#include "build/netease.inc"

static int g_fail = 0;
#define CHECK(c)                                                         \
    do {                                                                 \
        if (!(c)) {                                                      \
            std::printf("FAIL line %d: %s\n", __LINE__, #c);             \
            ++g_fail;                                                    \
        }                                                                \
    } while (0)

static void CheckShape(const std::vector<LyricsLine>& lines) {
    for (size_t i = 0; i < lines.size(); ++i) {
        const LyricsLine& l = lines[i];
        if (i) CHECK(l.timeMs >= lines[i - 1].timeMs);
        CHECK(l.endMs > l.timeMs);
        for (size_t w = 0; w < l.words.size(); ++w) {
            CHECK(l.words[w].charStart < l.text.size());
            if (w) {
                CHECK(l.words[w].charStart > l.words[w - 1].charStart);
                CHECK(l.words[w].startMs >= l.words[w - 1].startMs);
            }
        }
    }
}

int wmain(int argc, wchar_t** argv) {
    using namespace NetEaseLyrics;

    // TopField only reads the object's own keys.
    {
        std::string v;
        CHECK(TopField(R"({"album":{"name":"A","artist":{"name":""}},"name":"Song","duration":201000})", "name", &v) && v == "Song");
        CHECK(TopField(R"({"a":[1,{"b":2}],"b":  3 })", "b", &v) && v == "3");
        CHECK(TopField(R"({"x":{"y":"}"},"z":"q\"r"})", "z", &v) && v == "q\\\"r");
        CHECK(!TopField(R"({"x":{"name":"n"}})", "name", &v));
        CHECK(!TopField(R"({"name":"unterminated)", "name", &v));
    }

    // Search: nested names don't leak, escapes decode, odd entries are skipped.
    {
        const std::string body = R"({"result":{"songs":[
            {"album":{"name":"Alb","artist":{"name":""}},"id":42,"name":"Caf\u00e9 \"Song\"","artists":[{"name":"First"},{"name":"Second"}],"duration":215400},
            {"id":"notanumber","name":"Bad"},
            {"id":7,"name":"No Artists","duration":-5},
            {"id":8,"name":"Emoji \ud83c\udfb5"}
        ],"songCount":3},"code":200})";
        const std::vector<Song> s = ParseSearch(body);
        CHECK(s.size() == 3);
        if (s.size() == 3) {
            CHECK(s[0].id == "42");
            CHECK(s[0].title == L"Caf\u00e9 \"Song\"");
            CHECK(s[0].artists == L"First, Second");
            CHECK(s[0].durationSec == 215);
            CHECK(s[1].durationSec == 0 && s[1].artists.empty());
            CHECK(s[2].title == L"Emoji \U0001F3B5");
        }
        CHECK(ParseSearch(R"({"code":400})").empty());
    }

    // yrc: credits skipped, words placed, brackets normalised, a "(" in the lyric kept as text.
    {
        const std::wstring yrc =
            L"{\"t\":0,\"c\":[{\"tx\":\"\u4f5c\u8bcd: \"},{\"tx\":\"Someone\"}]}\n"
            L"[5000,2000](5000,400,0)Second (5400,600,0)line\n"
            L"[1000,3000](1000,500,0)Hello (1500,300,0)there (1800,900,0)world\n"
            L"[8000,1500](8000,300,0)\uff08(8300,500,0)Oh (8800,400,0)yeah\uff09\n"
            L"[10000,900](10000,400,0)Hey (hey) (10400,400,0)you\n"
            L"[12000,500](12000,0,0)   \n"
            L"[13000,800](13000,200,0)\u4f5c\u66f2 : Someone\n"
            L"garbage row\n[x,1](1,1,0)bad\n";
        const std::vector<LyricsLine> l = ParseYrc(yrc);
        CheckShape(l);
        CHECK(l.size() == 4);
        if (l.size() == 4) {
            CHECK(l[0].text == L"Hello there world" && l[0].timeMs == 1000 && l[0].endMs == 4000);
            CHECK(l[0].words.size() == 3 && l[0].words[1].charStart == 6 && l[0].words[1].startMs == 1500);
            CHECK(l[1].text == L"Second line");
            CHECK(l[2].text == L"(Oh yeah)");
            CHECK(l[2].words.size() == 3 && l[2].words[1].charStart == 1);
            CHECK(l[3].text == L"Hey (hey) you" && l[3].words.size() == 2 && l[3].words[1].charStart == 10);
        }
    }

    // A word that lost its space ("wasI", "knowthis") gets it back when the song is timed by words; a song timed
    // by syllables keeps its joins.
    {
        std::wstring yrc;
        for (int i = 0; i < 40; ++i) yrc += L"[" + std::to_wstring(1000 + i * 3000) + L",2000](" + std::to_wstring(1000 + i * 3000) + L",300,0)We (" + std::to_wstring(1300 + i * 3000) + L",300,0)are (" + std::to_wstring(1600 + i * 3000) + L",300,0)fine\n";
        yrc += L"[190000,3000](190000,300,0)How (190300,300,0)was(190600,300,0)I (190900,300,0)to (191200,300,0)know(191500,300,0)this\n";
        std::vector<LyricsLine> l = ParseYrc(yrc);
        CheckShape(l);
        CHECK(!l.empty() && l.back().text == L"How was I to know this");
        if (!l.empty() && l.back().words.size() == 6) {
            const LyricsLine& b = l.back();
            CHECK(b.text.substr(b.words[2].charStart, 1) == L"I" && b.text.substr(b.words[5].charStart, 4) == L"this");
        }
        l = ParseYrc(L"[1000,3000](1000,300,0)Ech(1300,300,0)oing (1600,300,0)to(1900,300,0)night\n"
                     L"[5000,3000](5000,300,0)Whis(5300,300,0)pers (5600,300,0)on\n");
        CHECK(l.size() == 2 && l[0].text == L"Echoing tonight" && l[1].text == L"Whispers on");
        l = ParseYrc(L"[1000,3000](1000,300,0)你(1300,300,0)好\n");  // written without spaces
        CHECK(l.size() == 1 && l[0].text == L"你好");
        // Spaces before the first stamp are trimmed: the words must still start on their own letters.
        l = ParseYrc(L"[1000,3000]  (1000,300,0)Hold (1300,300,0)on\n");
        CHECK(l.size() == 1 && l[0].text == L"Hold on" && l[0].words.size() == 2 &&
              l[0].words[0].charStart == 0 && l[0].text.substr(l[0].words[1].charStart, 2) == L"on");
    }

    // Lyric body: both parts found, instrumental flagged.
    {
        LyricBody b = ParseLyricBody(R"({"lrc":{"version":3,"lyric":"[00:01.00]a\n[00:02.00]b"},"klyric":{"lyric":""},"yrc":{"version":1,"lyric":"[1000,500](1000,500,0)a"},"code":200})");
        CHECK(b.lrc == L"[00:01.00]a\n[00:02.00]b" && b.yrc == L"[1000,500](1000,500,0)a" && !b.instrumental);
        b = ParseLyricBody("{\"lrc\":{\"lyric\":\"[00:00.00]\u7eaf\u97f3\u4e50\uff0c\u8bf7\u6b23\u8d4f\"}}");
        CHECK(b.instrumental);
        CHECK(IsCreditLine(L"\u4f5c\u8bcd : X") && !IsCreditLine(L"Time: the final frontier") && !IsCreditLine(L"Hello"));
    }

    // Fuzz: random and mutated input never breaks the shape (UBSan / hardened libc++ catch the rest).
    {
        std::mt19937 rng(1234);
        const std::wstring seed = L"[1000,3000](1000,500,0)Hello (1500,300,0)there\uff08(1800,900,0)x\n";
        const wchar_t alphabet[] = L"[](),0123456789 -\n\uff08\uff09ab";
        for (int it = 0; it < 20000; ++it) {
            std::wstring s = seed;
            const int edits = 1 + static_cast<int>(rng() % 6);
            for (int e = 0; e < edits; ++e) {
                const size_t at = rng() % (s.size() + 1);
                const wchar_t ch = alphabet[rng() % (sizeof(alphabet) / sizeof(wchar_t) - 1)];
                switch (rng() % 3) {
                    case 0: s.insert(s.begin() + at, ch); break;
                    case 1: if (at < s.size()) s.erase(s.begin() + at); break;
                    default: if (at < s.size()) s[at] = ch; break;
                }
            }
            CheckShape(ParseYrc(s));
            std::string j(s.begin(), s.end());
            for (char& c : j) if (static_cast<unsigned char>(c) > 127) c = '{';
            (void)ParseSearch("{\"result\":{\"songs\":[" + j + "]}}");
            (void)ParseLyricBody(j);
            std::string v;
            (void)TopField(j, "id", &v);
            (void)Unescape("\\u" + j.substr(0, 5) + "\\ud800\\u12");
        }
        if (g_fail) return 1;
    }

    // Real answers saved by hand, summarised.
    for (int a = 1; a < argc; ++a) {
        std::ifstream f(argv[a], std::ios::binary);
        std::stringstream ss;
        ss << f.rdbuf();
        const LyricBody b = ParseLyricBody(ss.str());
        const std::vector<LyricsLine> l = ParseYrc(b.yrc);
        CheckShape(l);
        size_t worded = 0;
        for (const LyricsLine& x : l) worded += x.words.empty() ? 0 : 1;
        std::printf("%ls: %zu yrc lines, %zu with words%s\n", argv[a], l.size(), worded,
                    b.instrumental ? ", instrumental" : "");
        if (!l.empty()) std::printf("  first: %lld ms, %zu words\n", static_cast<long long>(l[0].timeMs), l[0].words.size());
    }

    if (g_fail) {
        std::printf("%d NetEase check(s) failed\n", g_fail);
        return 1;
    }
    std::printf("all NetEase checks passed\n");
    return 0;
}
