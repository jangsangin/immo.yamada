package immo.yamada;

import android.icu.util.Calendar;
import android.icu.util.TimeZone;
import android.icu.util.ULocale;
import java.time.LocalDate;
import java.util.HashMap;
import java.util.Map;

/** 한국 음력(단기 달력, 서울 기준 자오선)을 안드로이드 내장 ICU로 양력으로 바꾼다. */
final class DangiLunar implements CalendarDays.Lunar {
    static final DangiLunar INSTANCE = new DangiLunar();
    private final Map<String, LocalDate> cache = new HashMap<>();

    private DangiLunar() {
    }

    @Override public synchronized LocalDate toSolar(int lunarYear, int month, int day, boolean leapMonth) {
        String key = lunarYear + "-" + month + "-" + day + (leapMonth ? "L" : "");
        if (cache.containsKey(key)) return cache.get(key);
        LocalDate result = null;
        try {
            TimeZone seoul = TimeZone.getTimeZone("Asia/Seoul");
            Calendar dangi = Calendar.getInstance(seoul, new ULocale("ko_KR@calendar=dangi"));
            // 양력 3월 1일은 항상 같은 해 음력 안(설날은 늦어도 2월 20일)이라, 거기서 ICU 연도 값을 얻는다.
            Calendar march = Calendar.getInstance(seoul, ULocale.KOREA);
            march.clear();
            march.set(lunarYear, Calendar.MARCH, 1, 12, 0, 0);
            dangi.setTimeInMillis(march.getTimeInMillis());
            int extendedYear = dangi.get(Calendar.EXTENDED_YEAR);
            dangi.clear();
            dangi.set(Calendar.EXTENDED_YEAR, extendedYear);
            dangi.set(Calendar.MONTH, month - 1);
            dangi.set(Calendar.IS_LEAP_MONTH, leapMonth ? 1 : 0);
            dangi.set(Calendar.DAY_OF_MONTH, day);
            dangi.set(Calendar.HOUR_OF_DAY, 12);
            dangi.setLenient(false);
            long millis = dangi.getTimeInMillis();
            Calendar gregorian = Calendar.getInstance(seoul, ULocale.KOREA);
            gregorian.setTimeInMillis(millis);
            result = LocalDate.of(gregorian.get(Calendar.YEAR), gregorian.get(Calendar.MONTH) + 1,
                    gregorian.get(Calendar.DAY_OF_MONTH));
        } catch (RuntimeException missing) {
            // 존재하지 않는 음력 날짜(작은 달의 30일, 없는 윤달 등)
            result = null;
        }
        cache.put(key, result);
        return result;
    }
}
