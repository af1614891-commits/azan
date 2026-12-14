package com.example.prayerwidget;

import java.util.Calendar;
import java.util.Locale;
import java.util.TimeZone;

public class PrayerCalculator {

    public static class DayPrayers {
        public final String cityName;
        public final String fajr;
        public final String dhuhr;
        public final String asr;
        public final String maghrib;
        public final String isha;
        public final String nextPrayerLabel;

        public DayPrayers(String cityName, String fajr, String dhuhr, String asr,
                          String maghrib, String isha, String nextPrayerLabel) {
            this.cityName = cityName;
            this.fajr = fajr;
            this.dhuhr = dhuhr;
            this.asr = asr;
            this.maghrib = maghrib;
            this.isha = isha;
            this.nextPrayerLabel = nextPrayerLabel;
        }
    }

    public static final double DEFAULT_LAT = 29.0661;
    public static final double DEFAULT_LNG = 31.0994;

    public static DayPrayers calculateForToday(String cityName, double lat, double lng) {
        Calendar now = Calendar.getInstance();
        int year = now.get(Calendar.YEAR);
        int month = now.get(Calendar.MONTH) + 1;
        int day = now.get(Calendar.DAY_OF_MONTH);

        double tz = TimeZone.getDefault().getOffset(now.getTimeInMillis()) / 3600000.0;
        double[] times = computePrayerTimes(year, month, day, lat, lng, tz);

        String fajrStr = format12h(times[0]);
        String dhuhrStr = format12h(times[2]);
        String asrStr = format12h(times[3]);
        String maghribStr = format12h(times[4]);
        String ishaStr = format12h(times[5]);

        double currentHours = now.get(Calendar.HOUR_OF_DAY)
                + (now.get(Calendar.MINUTE) / 60.0)
                + (now.get(Calendar.SECOND) / 3600.0);

        String[] names = {"الفجر", "الظهر", "العصر", "المغرب", "العشاء"};
        double[] hours = {times[0], times[2], times[3], times[4], times[5]};
        String[] formatted = {fajrStr, dhuhrStr, asrStr, maghribStr, ishaStr};

        String nextLabel = "الصلاة القادمة: الفجر — " + fajrStr;
        for (int i = 0; i < hours.length; i++) {
            if (currentHours < hours[i]) {
                nextLabel = "الصلاة القادمة: " + names[i] + " — " + formatted[i];
                break;
            }
        }

        return new DayPrayers(cityName, fajrStr, dhuhrStr, asrStr, maghribStr, ishaStr, nextLabel);
    }

    private static double[] computePrayerTimes(int year, int month, int day,
                                               double lat, double lng, double tz) {
        double jd = julianDate(year, month, day) - lng / (15.0 * 24.0);
        double[] eq = sunPosition(jd);
        double eqTime = eq[0];
        double decl = eq[1];

        double dhuhr = 12.0 + tz - (lng / 15.0) - eqTime;

        double fajrAngle = 19.5;
        double ishaAngle = 17.5;

        double fajrDiff = sunAngleTime(fajrAngle, lat, decl);
        double sunriseDiff = sunAngleTime(0.833, lat, decl);
        double asrDiff = asrTime(1.0, lat, decl);
        double maghribDiff = sunAngleTime(0.833, lat, decl);
        double ishaDiff = sunAngleTime(ishaAngle, lat, decl);

        double fajr = dhuhr - fajrDiff;
        double sunrise = dhuhr - sunriseDiff;
        double asr = dhuhr + asrDiff;
        double maghrib = dhuhr + maghribDiff;
        double isha = dhuhr + ishaDiff;

        return new double[]{fajr, sunrise, dhuhr, asr, maghrib, isha};
    }

    private static double julianDate(int year, int month, int day) {
        if (month <= 2) {
            year -= 1;
            month += 12;
        }
        double a = Math.floor(year / 100.0);
        double b = 2 - a + Math.floor(a / 4.0);
        return Math.floor(365.25 * (year + 4716))
                + Math.floor(30.6001 * (month + 1))
                + day + b - 1524.5;
    }

    private static double[] sunPosition(double jd) {
        double d = jd - 2451545.0;
        double g = fixAngle(357.529 + 0.98560028 * d);
        double q = fixAngle(280.459 + 0.98564736 * d);
        double l = fixAngle(q + 1.915 * Math.sin(Math.toRadians(g))
                + 0.020 * Math.sin(Math.toRadians(2 * g)));

        double e = 23.439 - 0.00000036 * d;
        double ra = Math.toDegrees(Math.atan2(
                Math.cos(Math.toRadians(e)) * Math.sin(Math.toRadians(l)),
                Math.cos(Math.toRadians(l))
        )) / 15.0;
        ra = fixHour(ra);

        double decl = Math.toDegrees(Math.asin(
                Math.sin(Math.toRadians(e)) * Math.sin(Math.toRadians(l))
        ));
        double eqTime = q / 15.0 - ra;
        return new double[]{eqTime, decl};
    }

    private static double sunAngleTime(double angle, double lat, double decl) {
        double cosH = (-Math.sin(Math.toRadians(angle))
                - Math.sin(Math.toRadians(lat)) * Math.sin(Math.toRadians(decl)))
                / (Math.cos(Math.toRadians(lat)) * Math.cos(Math.toRadians(decl)));
        cosH = Math.max(-1.0, Math.min(1.0, cosH));
        return Math.toDegrees(Math.acos(cosH)) / 15.0;
    }

    private static double asrTime(double factor, double lat, double decl) {
        double angle = -Math.toDegrees(Math.atan(1.0 / (factor + Math.tan(Math.toRadians(Math.abs(lat - decl))))));
        double cosH = (-Math.sin(Math.toRadians(angle))
                - Math.sin(Math.toRadians(lat)) * Math.sin(Math.toRadians(decl)))
                / (Math.cos(Math.toRadians(lat)) * Math.cos(Math.toRadians(decl)));
        cosH = Math.max(-1.0, Math.min(1.0, cosH));
        return Math.toDegrees(Math.acos(cosH)) / 15.0;
    }

    private static String format12h(double time) {
        if (Double.isNaN(time)) return "--:--";
        time = fixHour(time + 0.5 / 60.0);
        int hours24 = (int) Math.floor(time);
        int minutes = (int) Math.floor((time - hours24) * 60.0);

        String period = hours24 >= 12 ? "م" : "ص";
        int hours12 = hours24 % 12;
        if (hours12 == 0) hours12 = 12;

        return String.format(Locale.getDefault(), "%02d:%02d %s", hours12, minutes, period);
    }

    private static double fixAngle(double a) {
        a = a - 360.0 * Math.floor(a / 360.0);
        return a < 0 ? a + 360.0 : a;
    }

    private static double fixHour(double a) {
        a = a - 24.0 * Math.floor(a / 24.0);
        return a < 0 ? a + 24.0 : a;
    }
}
