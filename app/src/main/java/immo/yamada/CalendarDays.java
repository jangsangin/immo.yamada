package immo.yamada;

import java.time.DayOfWeek;
import java.time.LocalDate;
import java.time.MonthDay;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;

/**
 * 달력 위젯에 표시할 날짜 정보(국내 공휴일, 내 기념일, 폰 캘린더 일정)를 한곳에 모은다.
 * 안드로이드 의존성이 없어 시스템 UI와 앱 양쪽, 그리고 JVM 테스트에서 그대로 쓸 수 있다.
 */
final class CalendarDays {
    private CalendarDays() {
    }

    /** 음력 → 양력 변환. 안드로이드에서는 {@link DangiLunar}, 테스트에서는 표를 쓴다. */
    interface Lunar {
        /** 해당 음력 날짜가 없으면(예: 작은 달의 30일) null. */
        LocalDate toSolar(int lunarYear, int month, int day, boolean leapMonth);

        /** 음력 해의 12월 마지막 날(29일 또는 30일). */
        default LocalDate lastDayOfYear(int lunarYear) {
            LocalDate thirty = toSolar(lunarYear, 12, 30, false);
            return thirty != null ? thirty : toSolar(lunarYear, 12, 29, false);
        }
    }

    /** 하루에 붙는 표시 한 개. */
    record Entry(String title, boolean holiday) {
    }

    /** 내 기념일. 음력이면 매년 같은 음력 날짜를 양력으로 바꿔 표시한다. */
    record Anniversary(String title, int month, int day, boolean lunar, boolean holiday) {
        String serialize() {
            return (lunar ? "L" : "S") + (holiday ? "H" : "-") + "\t" + month + "\t" + day + "\t" + clean(title);
        }

        static Anniversary parse(String line) {
            String[] parts = line.split("\t", 4);
            if (parts.length != 4 || parts[0].length() < 2) return null;
            try {
                int month = Integer.parseInt(parts[1]);
                int day = Integer.parseInt(parts[2]);
                if (month < 1 || month > 12 || day < 1 || day > 31 || parts[3].isBlank()) return null;
                return new Anniversary(parts[3], month, day, parts[0].charAt(0) == 'L', parts[0].charAt(1) == 'H');
            } catch (NumberFormatException invalid) {
                return null;
            }
        }
    }

    static String clean(String title) {
        return title.replace('\t', ' ').replace('\n', ' ').replace('\r', ' ').trim();
    }

    static List<Anniversary> parseAnniversaries(String value) {
        List<Anniversary> result = new ArrayList<>();
        if (value == null || value.isEmpty()) return result;
        for (String line : value.split("\n")) {
            Anniversary anniversary = Anniversary.parse(line);
            if (anniversary != null) result.add(anniversary);
        }
        return result;
    }

    static String serializeAnniversaries(List<Anniversary> anniversaries) {
        StringBuilder builder = new StringBuilder();
        for (Anniversary anniversary : anniversaries) {
            if (builder.length() > 0) builder.append('\n');
            builder.append(anniversary.serialize());
        }
        return builder.toString();
    }

    /** 폰 캘린더 일정: "yyyy-MM-dd\t제목" 줄 모음(앱이 만들어 시스템 UI로 보낸다). */
    static Map<LocalDate, List<String>> parseEvents(String value) {
        Map<LocalDate, List<String>> result = new TreeMap<>();
        if (value == null || value.isEmpty()) return result;
        for (String line : value.split("\n")) {
            int tab = line.indexOf('\t');
            if (tab <= 0) continue;
            try {
                LocalDate date = LocalDate.parse(line.substring(0, tab));
                result.computeIfAbsent(date, ignored -> new ArrayList<>()).add(line.substring(tab + 1));
            } catch (RuntimeException invalid) {
                // 잘못된 줄은 건너뛴다.
            }
        }
        return result;
    }

    // ---- 대한민국 공휴일 ------------------------------------------------------------

    private record Fixed(int month, int day, String title, boolean substitute, int since) {
    }

    // 대체공휴일 대상: 국경일(삼일절·제헌절·광복절·개천절·한글날), 어린이날, 부처님오신날, 성탄절, 노동절.
    // 신정·현충일은 대체공휴일이 없다. 제헌절·노동절은 2026년부터 공휴일.
    private static final List<Fixed> FIXED = List.of(
            new Fixed(1, 1, "신정", false, 0),
            new Fixed(3, 1, "삼일절", true, 0),
            new Fixed(5, 1, "노동절", true, 2026),
            new Fixed(5, 5, "어린이날", true, 0),
            new Fixed(6, 6, "현충일", false, 0),
            new Fixed(7, 17, "제헌절", true, 2026),
            new Fixed(8, 15, "광복절", true, 0),
            new Fixed(10, 3, "개천절", true, 0),
            new Fixed(10, 9, "한글날", true, 0),
            new Fixed(12, 25, "성탄절", true, 0));

    /** 한 해의 공휴일(대체공휴일 포함). 날짜 순서. */
    static Map<LocalDate, String> koreanHolidays(int year, Lunar lunar) {
        Map<LocalDate, String> days = new TreeMap<>();
        // 설날 연휴: 음력 섣달 그믐 ~ 1월 2일. 일요일이나 다른 공휴일과 겹치면 대체.
        List<LocalDate> seollal = threeDays(lunar.toSolar(year, 1, 1, false));
        // 추석 연휴: 음력 8월 14일 ~ 16일.
        List<LocalDate> chuseok = threeDays(lunar.toSolar(year, 8, 15, false));
        LocalDate buddha = lunar.toSolar(year, 4, 8, false);

        List<Object[]> singles = new ArrayList<>();
        for (Fixed fixed : FIXED) {
            if (year < fixed.since) continue;
            singles.add(new Object[]{LocalDate.of(year, fixed.month, fixed.day), fixed.title, fixed.substitute});
        }
        if (buddha != null) singles.add(new Object[]{buddha, "부처님오신날", true});

        for (LocalDate day : seollal) days.merge(day, "설날", CalendarDays::join);
        for (LocalDate day : chuseok) days.merge(day, "추석", CalendarDays::join);
        for (Object[] single : singles) days.merge((LocalDate) single[0], (String) single[1], CalendarDays::join);

        // 대체공휴일: 조건에 맞는 날 하나마다 하루씩, 다음 비공휴일 평일(연휴는 연휴 끝 다음)에 지정.
        //  - 설날·추석 연휴: 일요일이거나 다른 공휴일과 겹친 날
        //  - 대체 대상 공휴일: 토·일요일이거나 다른 공휴일과 겹친 날 (겹쳐도 하루만)
        Map<LocalDate, Integer> count = new TreeMap<>();
        for (LocalDate day : seollal) count.merge(day, 1, Integer::sum);
        for (LocalDate day : chuseok) count.merge(day, 1, Integer::sum);
        for (Object[] single : singles) count.merge((LocalDate) single[0], 1, Integer::sum);
        List<LocalDate[]> pending = new ArrayList<>();
        for (Map.Entry<LocalDate, Integer> entry : count.entrySet()) {
            LocalDate day = entry.getKey();
            boolean overlap = entry.getValue() > 1;
            List<LocalDate> period = seollal.contains(day) ? seollal : chuseok.contains(day) ? chuseok : null;
            boolean qualifies;
            if (period != null) {
                qualifies = day.getDayOfWeek() == DayOfWeek.SUNDAY || overlap;
            } else {
                boolean substitutable = false;
                for (Object[] single : singles) {
                    if (single[0].equals(day) && (Boolean) single[2]) substitutable = true;
                }
                boolean weekend = day.getDayOfWeek() == DayOfWeek.SATURDAY || day.getDayOfWeek() == DayOfWeek.SUNDAY;
                qualifies = substitutable && (weekend || overlap);
            }
            if (qualifies) pending.add(new LocalDate[]{day, period != null ? period.get(period.size() - 1) : day});
        }
        for (LocalDate[] item : pending) {
            LocalDate next = item[1].plusDays(1);
            while (days.containsKey(next) || next.getDayOfWeek() == DayOfWeek.SATURDAY
                    || next.getDayOfWeek() == DayOfWeek.SUNDAY) {
                next = next.plusDays(1);
            }
            days.put(next, "대체공휴일");
        }
        return days;
    }

    private static List<LocalDate> threeDays(LocalDate middle) {
        if (middle == null) return Collections.emptyList();
        return List.of(middle.minusDays(1), middle, middle.plusDays(1));
    }

    private static String join(String a, String b) {
        return a.equals(b) ? a : a + "·" + b;
    }

    // ---- 모으기 ------------------------------------------------------------------

    /** from(포함) ~ to(미포함) 사이 날짜별 표시 목록. */
    static Map<LocalDate, List<Entry>> collect(LocalDate from, LocalDate to, boolean holidays,
            List<Anniversary> anniversaries, Map<LocalDate, List<String>> events, Lunar lunar) {
        Map<LocalDate, List<Entry>> result = new TreeMap<>();
        for (int year = from.getYear() - 1; year <= to.getYear(); year++) {
            if (holidays && lunar != null) {
                for (Map.Entry<LocalDate, String> holiday : koreanHolidays(year, lunar).entrySet()) {
                    add(result, from, to, holiday.getKey(), new Entry(holiday.getValue(), true));
                }
            }
            for (Anniversary anniversary : anniversaries) {
                LocalDate day = anniversaryDate(anniversary, year, lunar);
                if (day != null) add(result, from, to, day, new Entry(anniversary.title(), anniversary.holiday()));
            }
        }
        if (events != null) {
            for (Map.Entry<LocalDate, List<String>> event : events.entrySet()) {
                for (String title : event.getValue()) add(result, from, to, event.getKey(), new Entry(title, false));
            }
        }
        return result;
    }

    static LocalDate anniversaryDate(Anniversary anniversary, int year, Lunar lunar) {
        if (anniversary.lunar()) {
            if (lunar == null) return null;
            LocalDate day = lunar.toSolar(year, anniversary.month(), anniversary.day(), false);
            // 작은 달이라 30일이 없으면 29일로.
            if (day == null && anniversary.day() == 30) day = lunar.toSolar(year, anniversary.month(), 29, false);
            return day;
        }
        MonthDay monthDay;
        try {
            monthDay = MonthDay.of(anniversary.month(), anniversary.day());
        } catch (RuntimeException invalid) {
            return null;
        }
        // 2월 29일은 윤년이 아니면 28일로.
        return monthDay.isValidYear(year) ? monthDay.atYear(year) : LocalDate.of(year, 2, 28);
    }

    private static void add(Map<LocalDate, List<Entry>> result, LocalDate from, LocalDate to, LocalDate day, Entry entry) {
        if (day.isBefore(from) || !day.isBefore(to)) return;
        List<Entry> list = result.computeIfAbsent(day, ignored -> new ArrayList<>());
        for (Entry existing : list) if (existing.title().equals(entry.title())) return;
        list.add(entry);
    }
}
