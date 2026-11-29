// Unit tests for the mod's clipboard payload builders. run.mjs extracts the block between
// "==ClipCore begin/end==" into build/clip_core.inc and runs this. Prints "ok ..." / "FAIL ..." per check.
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
    printf(failures ? "%d FAILED\n" : "all clip checks passed\n", failures);
    return failures ? 1 : 0;
}
