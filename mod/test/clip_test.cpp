// Unit tests for the mod's clipboard payload builders. run.mjs extracts the block between
// "==ClipCore begin/end==" into build/clip_core.inc and runs this. Prints "ok ..." / "FAIL ..." per check.
#include <algorithm>
#include <cstddef>
#include <cstdint>
#include <cstdio>
#include <cstring>
#include <string>
#include <vector>

#include "build/clip_core.inc"

using namespace ClipCore;

static int failures = 0;
static void Check(bool ok, const char* label) {
    printf("%s %s\n", ok ? "ok" : "FAIL", label);
    if (!ok) ++failures;
}

static uint32_t U32(const std::vector<uint8_t>& b, size_t at) {
    return uint32_t(b[at]) | uint32_t(b[at + 1]) << 8 | uint32_t(b[at + 2]) << 16 | uint32_t(b[at + 3]) << 24;
}

int main() {
    {
        const std::wstring path = L"C:\\Users\\me\\Downloads\\Island\\IMG_0001 \u00e9.jpg";
        const auto b = DropFilesBlob({path});
        Check(b.size() == 20 + (path.size() + 2) * 2, "DROPFILES: 20-byte header, the path, its NUL and the list's NUL");
        Check(U32(b, 0) == 20 && U32(b, 4) == 0 && U32(b, 8) == 0 && U32(b, 12) == 0 && U32(b, 16) == 1,
              "header: pFiles 20, point 0,0, fNC 0, fWide 1");
        std::wstring back;
        for (size_t i = 20; i + 1 < b.size(); i += 2) back.push_back(wchar_t(b[i] | (b[i + 1] << 8)));
        Check(back == path + L'\0' + L'\0', "the path reads back as UTF-16, double-NUL terminated");
        const auto two = DropFilesBlob({L"a.txt", L"b.txt"});
        Check(two.size() == 20 + (6 + 6 + 1) * 2, "two paths: each NUL-terminated, then the final NUL");
        Check(DropFilesBlob({}).empty() && DropFilesBlob({L""}).empty() && DropFilesBlob({std::wstring(L"a\0b", 3)}).empty(),
              "no path, an empty path or an embedded NUL gives nothing");
    }
    {
        // 2 x 2 image, top-down: red green / blue white.
        const std::vector<uint8_t> px = {0, 0, 255, 255, 0, 255, 0, 255, 255, 0, 0, 255, 255, 255, 255, 255};
        const auto d = DibFromBgra(2, 2, px);
        Check(d.size() == 40 + 16, "DIB: 40-byte header plus the pixels");
        Check(U32(d, 0) == 40 && U32(d, 4) == 2 && U32(d, 8) == 2 && d[12] == 1 && d[14] == 32 && U32(d, 16) == 0 &&
                  U32(d, 20) == 16,
              "header: size 40, 2 x 2, bottom-up, 1 plane, 32 bpp, BI_RGB, image size 16");
        Check(memcmp(d.data() + 40, px.data() + 8, 8) == 0 && memcmp(d.data() + 48, px.data(), 8) == 0,
              "rows are stored bottom row first");
        Check(DibFromBgra(0, 2, {}).empty() && DibFromBgra(2, 2, std::vector<uint8_t>(15)).empty() &&
                  DibFromBgra(20000, 1, std::vector<uint8_t>(80000)).empty(),
              "a zero size, a short buffer or an absurd width gives nothing");
    }
    {
        Check(IsPastableImage(L"C:\\x\\Photo.JPG") && IsPastableImage(L"shot.png") && IsPastableImage(L"a.webp"),
              "jpg / png / webp count as images, any case");
        Check(!IsPastableImage(L"report.pdf") && !IsPastableImage(L"C:\\pics.png\\notes") && !IsPastableImage(L"png"),
              "a PDF, a folder named .png, or no extension don't");
    }
    {
        const auto id = [](ClipItem& x) -> ClipItem& { return x; };
        std::vector<ClipItem> list;
        const auto text = [](uint64_t n, const wchar_t* t, int64_t at) {
            ClipItem it;
            it.id = n;
            it.text = t;
            it.at = at;
            return it;
        };
        ClipAdd(&list, text(1, L"freeze", 100), 3, id);
        ClipAdd(&list, text(2, L"hello", 200), 3, id);
        Check(list.size() == 2 && list[0].id == 2 && list[1].id == 1, "the newest copy comes first");
        list[1].sent = true;
        ClipAdd(&list, text(3, L"freeze", 300), 3, id);
        Check(list.size() == 2 && list[0].id == 1 && list[0].at == 300 && list[0].sent,
              "copying the same text again moves its entry to the front (and keeps it marked sent)");
        ClipItem img;
        img.id = 4;
        img.kind = ClipKind::Image;
        img.hash = 77;
        img.at = 400;
        img.paths = {L"C:\\s\\Image 1.png", L"C:\\s\\thumbs\\Image 1.png"};
        ClipAdd(&list, img, 3, id);
        ClipItem again = img;
        again.id = 5;
        again.paths = {L"C:\\s\\Image 2.png", L"C:\\s\\thumbs\\Image 2.png"};
        const auto dup = ClipAdd(&list, again, 3, id);
        Check(list.size() == 3 && list[0].id == 4 && dup.size() == 2 && dup[0] == L"C:\\s\\Image 2.png",
              "the same picture again keeps the first entry, and the new copy's files are given back to delete");
        const auto over = ClipAdd(&list, text(6, L"x", 500), 2, id);
        Check(list.size() == 2 && list[0].id == 6 && list[1].id == 4 && over.empty(),
              "over the cap the oldest entries go (a text owns no files)");
        const auto pruned = ClipPrune(&list, 450, id);
        Check(list.size() == 1 && list[0].id == 6 && pruned.size() == 2, "entries from before today go, with their files");
        ClipItem f1, f2;
        f1.kind = f2.kind = ClipKind::Files;
        f1.paths = {L"C:\\A\\Notes.zip"};
        f2.paths = {L"c:\\a\\notes.ZIP"};
        Check(SameContent(f1, f2) && OwnedFiles(f1).empty(), "the same files, whatever their case; copied files are never deleted");
    }
    {
        Check(ClipPreview(L"  line one\r\n\tline   two  ", 40) == L"line one line two", "a preview is one line");
        Check(ClipPreview(L"abcdefgh", 4) == L"abcd\u2026" && ClipPreview(L"abcd", 4) == L"abcd", "long text is cut with an ellipsis");
        Check(ClipAgo(1000, 990) == L"now" && ClipAgo(1000, 700) == L"5m" && ClipAgo(10000, 2000) == L"2h",
              "how long ago: now, minutes, hours");
    }
    {
        std::vector<ClipItem> items(2);
        items[0].id = 9;
        items[0].text = L"caf\u00e9 \u2603";
        items[0].app = L"Notepad";
        items[0].at = 1765000000;
        items[0].sent = true;
        items[1].kind = ClipKind::Files;
        items[1].paths = {L"C:\\a.txt", L"D:\\b c.pdf"};
        items[1].hash = 0x1122334455667788ull;
        const auto bytes = ClipSerialize(items);
        std::vector<ClipItem> back;
        Check(ClipParse(bytes, &back) && back.size() == 2 && back[0].text == items[0].text && back[0].app == L"Notepad" &&
                  back[0].at == 1765000000 && back[0].sent && back[0].id == 9 && back[1].kind == ClipKind::Files &&
                  back[1].paths == items[1].paths && back[1].hash == 0x1122334455667788ull && !back[1].sent,
              "the saved list reads back the same");
        std::vector<ClipItem> none;
        auto cut = bytes;
        cut.pop_back();
        auto extra = bytes;
        extra.push_back(0);
        auto bad = bytes;
        bad[9] = 7;  // the first entry's kind
        Check(!ClipParse(cut, &none) && !ClipParse(extra, &none) && !ClipParse(bad, &none) &&
                  !ClipParse({'D', 'I', 'C'}, &none) && none.empty(),
              "a cut, padded or damaged file reads as nothing");
    }
    printf(failures ? "%d FAILED\n" : "all clip checks passed\n", failures);
    return failures ? 1 : 0;
}
