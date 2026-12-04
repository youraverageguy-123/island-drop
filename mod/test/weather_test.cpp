// Tests the mod's weather and air-quality parsers (namespace WeatherData) on real answers saved in fixtures/:
// wttr.in j1 for Bangalore and Open-Meteo's air quality for the same place. run.mjs extracts the IslandDropCore,
// SkyCore and WeatherData blocks plus the two snapshot structs, and runs this with the fixtures folder.
#define WIN32_LEAN_AND_MEAN
#define NOMINMAX
#include <windows.h>
#include <winhttp.h>
#include <bcrypt.h>

#include <algorithm>
#include <array>
#include <atomic>
#include <cctype>
#include <climits>
#include <cmath>
#include <cstdint>
#include <cstdio>
#include <cstdlib>
#include <cstring>
#include <cwchar>
#include <cwctype>
#include <fstream>
#include <functional>
#include <mutex>
#include <sstream>
#include <string>
#include <string_view>
#include <thread>
#include <vector>

#include "build/island_core.inc"
#include "build/sky_core.inc"
#include "build/weather_structs.inc"

static double UnixNowUtc() { return 1795987800.0; }  // 2026-11-29 21:30 UTC, when the fixtures were saved
#include "build/weather_data.inc"

static int failures = 0;
static void Check(bool ok, const char* label) {
    printf("%s %s\n", ok ? "ok" : "FAIL", label);
    if (!ok) ++failures;
}

static std::string Read(const std::string& path) {
    std::ifstream f(path, std::ios::binary);
    std::stringstream ss;
    ss << f.rdbuf();
    return ss.str();
}

int main(int argc, char** argv) {
    const std::string dir = argc > 1 ? argv[1] : "fixtures";
    {
        WeatherSnapshot w;
        const std::string body = Read(dir + "/wttr-bangalore.json");
        Check(!body.empty() && WeatherData::ParseWttr(body, false, 330, &w), "wttr.in answer for Bangalore parses");
        Check(w.weatherCode == 113 && w.tempC == 17 && w.temperature == 17.0f, "code 113, 17 C");
        Check(w.city == L"Bangalore" && std::fabs(w.lat - 12.983) < 1e-6 && std::fabs(w.lon - 77.583) < 1e-6,
              "city and coordinates");
        Check(w.sunriseMin == 385 && w.sunsetMin == 1071 && w.moonriseMin == 1429 && w.moonsetMin == 705,
              "sunrise 06:25, sunset 17:51, moonrise 23:49, moonset 11:45");
        Check(w.moonPhase == "Waning Gibbous" && w.moonIllumination == 64, "moon: Waning Gibbous, 64%");
        Check(w.visibilityKm == 10 && w.uv == 0 && w.humidityPct == 88 && w.windKmph == 9, "visibility, UV, humidity, wind");
        Check(w.dewPointC > -50 && w.dewPointC < 20 && w.gustKmph >= 0, "dew point and gusts from the hourly slot");
        Check(w.maxTempC > -50 && w.minTempC > -50 && w.uvMax >= 0, "today's high, low and peak UV");
        // The parser keeps the slots still ahead of the real clock, so between midnight and 3 AM the first is 03:00 itself.
        Check(w.hourCount == 6 && w.hours[0].minutes >= 180 && w.hours[1].minutes == w.hours[0].minutes + 180 && w.hours[0].tempC > -50,
              "the next six 3-hourly forecasts, from 03:00 on");
        Check(w.utcOffsetMin == 330, "the place's UTC offset (+5:30) worked out from its sunrise, without the air-quality fetch");
        Check(w.windSpeed == L"9" && w.humidity == L"88" && !w.feelsLike.empty(), "the text the old dashboard shows");
        WeatherSnapshot f;
        WeatherData::ParseWttr(body, true, 330, &f);
        Check(std::fabs(f.temperature - 63.0f) < 1.5f && f.tempC == 17, "Fahrenheit for display, Celsius for the sky");
        WeatherSnapshot bad;
        Check(!WeatherData::ParseWttr("<html>Too many requests</html>", false, 0, &bad) && !bad.hasData, "a rate-limit page is refused");
        Check(!WeatherData::ParseWttr("{\"current_condition\":[]}", false, 0, &bad), "no current reading: refused");
        Check(!WeatherData::ParseWttr("{\"current_condition\":[{\"weatherCode\":\"113\",\"temp_C\":\"900\"}]}", false, 0, &bad),
              "an impossible temperature: refused");
        std::string deep(5000, '[');
        Check(!WeatherData::ParseWttr(deep, false, 0, &bad), "deep nesting: refused, no crash");
        WeatherSnapshot odd;
        WeatherData::ParseWttr("{\"current_condition\":[{\"weatherCode\":\"113\",\"temp_C\":\"20\",\"humidity\":\"250\","
                               "\"visibility\":\"-4\",\"weatherDesc\":[{\"value\":\"" + std::string(500, 'x') + "\"}]}]}",
                               false, 0, &odd);
        Check(odd.humidityPct < 0 && odd.visibilityKm < 0 && odd.weatherDesc.size() <= 40,
              "out-of-range numbers dropped, long text capped");
    }
    {
        AirQualitySnapshot a;
        int offset = INT_MIN;
        const std::string body = Read(dir + "/openmeteo-aq-bangalore.json");
        Check(!body.empty() && WeatherData::ParseAirQuality(body, &a, &offset), "Open-Meteo answer parses");
        Check(offset == 330, "Open-Meteo's UTC offset agrees (+5:30)");
        // Expected values computed independently (Python) from the same file with CPCB's averaging and bands.
        Check(a.naqi.value == 143 && a.naqi.category == 2 && a.naqi.dominant == SkyCore::Pollutant::O3,
              "NAQI 143, Moderate, led by ozone (max 8 h mean 129 ug/m3)");
        using P = SkyCore::Pollutant;
        Check(std::fabs(a.conc[int(P::Pm25)] - 30.76) < 0.05 && std::fabs(a.conc[int(P::Pm10)] - 32.36) < 0.05,
              "24 h means: PM2.5 30.8, PM10 32.4");
        Check(std::fabs(a.conc[int(P::Co)] - 0.43) < 0.01 && a.conc[int(P::Nh3)] < 0, "CO in mg/m3; ammonia missing");
        Check(a.usAqi == 89 && a.euAqi == 53, "US and EU AQI as reported");
        Check(a.pm25Hours[23] >= 0 && a.pm25Hours[0] >= 0, "24 hours of PM2.5 for the sparkline");
        AirQualitySnapshot b;
        Check(!WeatherData::ParseAirQuality("{\"error\":true,\"reason\":\"x\"}", &b, &offset), "an error answer is refused");
    }
    printf(failures ? "%d FAILED\n" : "all weather checks passed\n", failures);
    return failures ? 1 : 0;
}
