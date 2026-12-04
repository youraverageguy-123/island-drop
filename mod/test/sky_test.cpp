// Unit tests for the mod's sky maths: sun position, day phase, moon phase, weather classification and India's
// CPCB air quality index. run.mjs extracts the "==SkyCore begin/end==" block into build/sky_core.inc and runs
// this. Prints "ok ..." / "FAIL ..." per check.
#include <algorithm>
#include <cmath>
#include <cstdint>
#include <cstdio>
#include <cstring>
#include <string>
#include <vector>

#include "build/sky_core.inc"

using namespace SkyCore;

static int failures = 0;
static void Check(bool ok, const char* label) {
    printf("%s %s\n", ok ? "ok" : "FAIL", label);
    if (!ok) ++failures;
}

// Seconds since 1970 for a UTC date and time (proleptic Gregorian).
static double Utc(int y, int mo, int d, int h = 0, int mi = 0) {
    y -= mo <= 2;
    const int era = (y >= 0 ? y : y - 399) / 400;
    const int yoe = y - era * 400;
    const int doy = (153 * (mo + (mo > 2 ? -3 : 9)) + 2) / 5 + d - 1;
    const int doe = yoe * 365 + yoe / 4 - yoe / 100 + doy;
    const long long days = (long long)era * 146097 + doe - 719468;
    return double(days * 86400 + h * 3600 + mi * 60);
}

int main() {
    const double lat = 12.983, lon = 77.583;  // Bangalore, as wttr.in reported it
    {
        // wttr.in for 2026-11-30: sunrise 06:25, sunset 05:51 PM (IST = UTC+5:30).
        const Sun s = SolarPosition(lat, lon, Utc(2026, 11, 30, 6, 0));
        Check(std::fabs(s.sunriseUtcMin - (6 * 60 + 25 - 330)) <= 3, "Bangalore sunrise matches wttr.in (06:25 IST) within 3 min");
        Check(std::fabs(s.sunsetUtcMin - (17 * 60 + 51 - 330)) <= 3, "Bangalore sunset matches wttr.in (17:51 IST) within 3 min");
        const Sun noon = SolarPosition(lat, lon, Utc(2026, 11, 30, 6, 40));   // ~12:10 IST
        Check(noon.elevation > 53 && noon.elevation < 58, "midday sun in Bangalore in late November is ~55 deg high");
        Check(PhaseOf(noon) == DayPhase::Day, "midday is Day");
        const Sun night = SolarPosition(lat, lon, Utc(2026, 11, 29, 21, 30));  // 03:00 IST
        Check(night.elevation < -40 && PhaseOf(night) == DayPhase::Night, "3 AM is Night (the bug: it showed a sun)");
        const Sun dawn = SolarPosition(lat, lon, Utc(2026, 11, 30, 0, 45));    // 06:15 IST
        Check(PhaseOf(dawn) == DayPhase::Dawn, "06:15 IST is dawn (civil twilight before sunrise)");
        const Sun rise = SolarPosition(lat, lon, Utc(2026, 11, 30, 0, 56));    // 06:26 IST
        Check(PhaseOf(rise) == DayPhase::Sunrise, "06:26 IST is sunrise");
        const Sun gold = SolarPosition(lat, lon, Utc(2026, 11, 30, 12, 0));    // 17:30 IST
        Check(PhaseOf(gold) == DayPhase::Golden && !gold.morning, "17:30 IST is evening golden hour");
        const Sun dusk = SolarPosition(lat, lon, Utc(2026, 11, 30, 12, 30));   // 18:00 IST
        Check(PhaseOf(dusk) == DayPhase::Dusk, "18:00 IST is dusk");
        const Sun eq = SolarPosition(0, 0, Utc(2026, 3, 20, 12, 7));
        Check(eq.elevation > 88, "equator at the March equinox, noon: sun overhead");
        const Sun arctic = SolarPosition(78.2, 15.6, Utc(2026, 12, 21, 12, 0));
        Check(arctic.sunriseUtcMin < 0 && PhaseOf(arctic) == DayPhase::Night, "Svalbard in December: polar night, no sunrise");
    }
    {
        const Moon eclipseFull = MoonAt(Utc(2026, 3, 3, 11, 38));   // total lunar eclipse
        Check(eclipseFull.phase == 4 && eclipseFull.lit > 0.97, "3 Mar 2026 (lunar eclipse): full moon");
        const Moon eclipseNew = MoonAt(Utc(2026, 8, 12, 17, 46));   // total solar eclipse
        Check(eclipseNew.phase == 0 && eclipseNew.lit < 0.03, "12 Aug 2026 (solar eclipse): new moon");
        const Moon today = MoonAt(Utc(2026, 11, 29, 21, 30));
        Check(today.phase == 5 && !today.waxing && today.lit > 0.55 && today.lit < 0.80,
              "30 Nov 2026: waning gibbous (wttr.in said 64%; 72% at 03:00 IST, 5.3 days after full)");
        const Moon rep = MoonFromReport("Waning Gibbous", 64, today);
        Check(rep.phase == 5 && !rep.waxing && std::fabs(rep.lit - 0.64) < 1e-9 && rep.age > 0.5,
              "wttr.in's report is used as given, on the waning side");
        const Moon firstQ = MoonFromReport("First Quarter", 50, today);
        Check(firstQ.waxing && firstQ.phase == 2, "first quarter is waxing");
        Check(MoonFromReport("Full Moon", 100, today).phase == 4, "full moon by name");
        Check(MoonFromReport("Waning Crescent", 42, today).phase == 7, "wttr.in's 'Waning Crescent' at 42% stays a crescent");
        Check(MoonFromReport("x", 140, today).lit == today.lit, "an impossible illumination falls back to the computed moon");
        Check(std::string(PhaseName(7)) == "Waning crescent", "phase names");
    }
    {
        Check(ClockMinutes("06:25 AM") == 385 && ClockMinutes("05:51 PM") == 1071, "clock times parse");
        Check(ClockMinutes("12:05 AM") == 5 && ClockMinutes("12:30 PM") == 750, "12 AM is midnight, 12 PM is noon");
        Check(ClockMinutes("No moonrise") == -1 && ClockMinutes("25:00") == -1 && ClockMinutes("13:00 PM") == -1, "bad times refused");
        Check(MoonUp(1429, 705, 180) && !MoonUp(1429, 705, 780), "moon rose 23:49, sets 11:45: up at 3 AM, down at 1 PM");
        Check(MoonUp(600, 1300, 700) && !MoonUp(600, 1300, 100), "moon up between rise and set");
        Check(MoonUp(-1, -1, 300), "unknown rise and set: assume up");
    }
    {
        Conditions c;
        c.code = 113;
        c.phase = DayPhase::Night;
        Sky s = ClassifySky(c);
        Check(s.scene == Scene::Clear && std::string(Headline(s, c.phase)) == "Clear night", "113 at night: Clear night, not Sunny");
        c.phase = DayPhase::Day;
        Check(std::string(Headline(ClassifySky(c), c.phase)) == "Sunny", "113 by day: Sunny");
        c.code = 389;
        s = ClassifySky(c);
        Check(s.scene == Scene::Thunderstorm && s.intensity == 3 && std::string(Headline(s, c.phase)) == "Thunderstorm", "389: thunderstorm");
        c.code = 200;
        Check(ClassifySky(c).scene == Scene::ThunderNearby, "200: thunder nearby (lightning, no rain)");
        c.code = 308;
        Check(std::string(Headline(ClassifySky(c), c.phase)) == "Heavy rain" && Moves(ClassifySky(c)), "308: heavy rain, animated");
        c.code = 266;
        Check(ClassifySky(c).scene == Scene::Drizzle, "266: drizzle");
        c.code = 176;
        s = ClassifySky(c);
        Check(s.scene == Scene::Cloudy && s.nearby == Scene::Rain && !Moves(s) && std::string(Headline(s, c.phase)) == "Rain nearby",
              "176 'patchy rain nearby': clouds, 'Rain nearby', no rain falling here");
        c.code = 293; c.precipMm = 0.0;
        s = ClassifySky(c);
        Check(s.nearby == Scene::Rain && !Moves(s), "light rain on the code but 0 mm measured: nearby");
        c.precipMm = 0.6;
        Check(ClassifySky(c).scene == Scene::Rain, "light rain with 0.6 mm measured: rain");
        c.code = 308; c.precipMm = 0.0;
        Check(ClassifySky(c).scene == Scene::Rain, "heavy rain on the code is trusted even at 0 mm");
        c.precipMm = -1;
        c.code = 113; c.visibilityKm = 4; c.humidity = 95;
        Check(ClassifySky(c).scene == Scene::Mist, "4 km visibility, 95% humidity: mist");
        c.humidity = 40;
        s = ClassifySky(c);
        Check(s.scene == Scene::Haze && !s.Has(kSmog) && std::string(Headline(s, c.phase)) == "Hazy", "4 km, 40% humidity: haze");
        c.visibilityKm = 10; c.pm25 = 130;
        s = ClassifySky(c);
        Check(s.scene == Scene::Haze && s.Has(kSmog) && std::string(Headline(s, c.phase)) == "Smog", "PM2.5 130 on a clear day: smog");
        c.pm25 = -1; c.visibilityKm = 0.4;
        Check(ClassifySky(c).scene == Scene::Fog, "400 m visibility: fog");
        c.visibilityKm = 10; c.humidity = 88; c.phase = DayPhase::Night; c.tempC = 17; c.dewPointC = 15.5; c.windKmph = 9;
        s = ClassifySky(c);
        Check(s.Has(kDew) && !s.Has(kFrost), "calm clear night, 1.5 C above the dew point: dew");
        c.tempC = 1; c.dewPointC = 0;
        Check(ClassifySky(c).Has(kFrost), "same at 1 C: frost");
        c.phase = DayPhase::Day;
        Check(!ClassifySky(c).Has(kDew) && !ClassifySky(c).Has(kFrost), "no dew or frost forecast in the middle of the day");
        c.tempC = 20; c.dewPointC = 5; c.windKmph = 15; c.gustKmph = 45;
        s = ClassifySky(c);
        Check(s.Has(kWindy) && !s.Has(kGale) && Moves(s), "gusts of 45: windy, animated");
        c.windKmph = 55;
        s = ClassifySky(c);
        Check(s.Has(kGale) && std::string(Headline(s, c.phase)) == "Gale", "55 km/h: gale");
        c.windKmph = 5; c.gustKmph = 10; c.feelsLikeC = 42; c.uv = 9;
        s = ClassifySky(c);
        Check(s.Has(kHeat) && s.Has(kHighUv) && !Moves(s), "feels like 42, UV 9: heat, high UV, calm");
        c.phase = DayPhase::Night;
        Check(!ClassifySky(c).Has(kHighUv), "no UV warning at night");
        Check(std::fabs(DewPoint(17, 88) - 15.0) < 0.3, "dew point from temperature and humidity");
    }
    {
        Check(std::fabs(CpcbSubIndex(Pollutant::Pm25, 45) - 75) < 1e-9, "PM2.5 45 ug/m3 -> 75");
        Check(std::fabs(CpcbSubIndex(Pollutant::Pm10, 120) - 113.333) < 0.01, "PM10 120 -> 113");
        Check(CpcbSubIndex(Pollutant::Co, 2.0) == 100 && CpcbSubIndex(Pollutant::Pm25, 900) == 500, "CO 2 mg/m3 -> 100; capped at 500");
        Check(CpcbSubIndex(Pollutant::Pm25, -1) < 0 && CpcbSubIndex(Pollutant::Pm25, NAN) < 0, "missing or NaN: no sub-index");
        double conc[7] = {45, 120, 30, -1, -1, -1, -1};
        Aqi a = CpcbNaqi(conc);
        Check(a.value == 113 && a.category == 2 && a.dominant == Pollutant::Pm10, "PM2.5 45, PM10 120, NO2 30: 113 Moderate, PM10 leads");
        double two[7] = {45, 120, -1, -1, -1, -1, -1};
        Check(CpcbNaqi(two).value == -1, "only two pollutants: no index");
        double noPm[7] = {-1, -1, 30, 20, 50, -1, -1};
        Check(CpcbNaqi(noPm).value == -1, "no PM2.5 or PM10: no index");
        Check(CpcbCategory(50) == 0 && CpcbCategory(51) == 1 && CpcbCategory(201) == 3 && CpcbCategory(450) == 5, "category edges");
        Check(std::string(CpcbCategoryName(4)) == "Very poor" && CpcbColor(0) == 0x009865, "names and colours");
        Check(UsCategory(85) == 1 && EuCategory(50) == 2, "US and EU bands");
        std::vector<double> v(48, 10.0);
        for (int i = 30; i < 38; ++i) v[size_t(i)] = 50.0;
        Check(std::fabs(MeanEnding(v, 47, 24, 16) - (16 * 10.0 + 8 * 50.0) / 24) < 1e-9, "24 h mean");
        Check(std::fabs(MeanEnding(v, 29, 24, 16) - 10.0) < 1e-9, "24 h mean before the spike");
        Check(std::fabs(Max8hMean(v, 47) - 50.0) < 1e-9, "the highest 8 h mean in the last day");
        std::vector<double> gaps(48, -1.0);
        gaps[47] = 20;
        Check(MeanEnding(gaps, 47, 24, 16) < 0, "too few hours: no mean");
    }
    printf(failures ? "%d FAILED\n" : "all sky checks passed\n", failures);
    return failures ? 1 : 0;
}
