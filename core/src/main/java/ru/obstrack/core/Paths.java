package ru.obstrack.core;

import java.time.LocalDate;
import java.time.temporal.IsoFields;
import java.util.Locale;
import java.util.UUID;

final class Paths {
    static final String ROOT = "Tracker";
    static final String TASKS = ROOT + "/Задачи";
    static final String TRIGGERS = ROOT + "/Триггеры";
    static final String DAYS = ROOT + "/Хроника";
    static final String BACKLOG = ROOT + "/Бэклог.md";
    static final String ARCHIVE = ROOT + "/Архив повторов";
    static final String PLANS = ROOT + "/Планы.md";
    static final String CLOSED = ROOT + "/Завершенные.md";
    static final String TRIGGER_HISTORY = ROOT + "/История триггеров";
    static final String LOCATIONS = ROOT + "/Местоположения.md";
    static final String SCHEMA = ROOT + "/Формат.md";
    private static final String[] MONTHS = {"январь", "февраль", "март", "апрель", "май",
            "июнь", "июль", "август", "сентябрь", "октябрь", "ноябрь", "декабрь"};

    private Paths() {}

    static String task(Task task) {
        return task(task.id());
    }

    static String task(UUID id) {
        return TASKS + "/" + id.toString().substring(0, 2) + "/" + id + ".md";
    }

    static String triggerHistory(UUID id) { return TRIGGER_HISTORY + "/" + id + ".md"; }
    static String trigger(UUID id) { return TRIGGERS + "/" + id + ".md"; }
    static String plan(LocalDate date) { return day(date) + "/План.md"; }
    static String results(LocalDate date) { return day(date) + "/Итоги.md"; }

    static String parent(String path) {
        return path.substring(0, path.lastIndexOf('/'));
    }

    static String day(LocalDate date) {
        int month = date.getMonthValue();
        String folder = String.format(Locale.ROOT, "%02d-%s", month, MONTHS[month - 1]);
        return DAYS + "/" + date.getYear() + "/" + date.get(IsoFields.QUARTER_OF_YEAR)
                + "/" + folder + "/" + date.get(IsoFields.WEEK_BASED_YEAR)
                + "-" + date.get(IsoFields.WEEK_OF_WEEK_BASED_YEAR) + "-неделя/" + date;
    }
}
