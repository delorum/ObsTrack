package ru.obstrack.core;

import java.nio.charset.StandardCharsets;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

import static ru.obstrack.core.Trigger.Mode.AFTER_DONE;
import static ru.obstrack.core.Trigger.Mode.CALENDAR;
import static ru.obstrack.core.Trigger.Unit.*;

final class DefaultTriggers {
    private static final String HOME = "Квартира";
    private static final String COUNTRY = "Дача";
    private static final String LAPTOP = "За ноутом";

    static List<Trigger> forDate(LocalDate today) {
        var list = new ArrayList<Trigger>();
        LocalDate april = next(today, 4, 20);
        LocalDate july = next(today, 7, 20);
        list.add(make("bath", "Почистить ванну", HOME, AFTER_DONE, DAYS, 7, today, null));
        list.add(make("aquarium", "Поменять воду в аквариуме", HOME, AFTER_DONE, DAYS, 7, today, null));
        list.add(make("haircut", "Постричься", Task.ANYWHERE, AFTER_DONE, DAYS, 25, today, null));
        list.add(make("meter-home", "Подать показания счетчиков в квартире", HOME, CALENDAR, MONTHS, 1, today.withDayOfMonth(15), 4));
        list.add(make("meter-country", "Подать показания счетчиков на даче", COUNTRY, CALENDAR, MONTHS, 1, today.withDayOfMonth(15), 4));
        list.add(make("checkup", "Записаться на чекап", Task.ANYWHERE, CALENDAR, YEARS, 1, next(today, 9, 15), null));
        list.add(make("backup-yandex", "Выполнить бэкап в Яндекс Диск", LAPTOP, AFTER_DONE, DAYS, 7, today, null));
        list.add(make("backup-disc", "Выполнить бэкап на лазерный диск", LAPTOP, AFTER_DONE, DAYS, 90, today, null));
        list.add(make("backup-clean", "Удалить лишние бэкапы", LAPTOP, AFTER_DONE, DAYS, 7, today, null));
        list.add(make("diary", "Очистить дневниковые заметки", LAPTOP, AFTER_DONE, DAYS, 7, today, null));
        list.add(make("dishwasher", "Выполнить очистку посудомойки", HOME, AFTER_DONE, DAYS, 90, today, null));
        list.add(make("septic", "Выполнить обслуживание септика на даче", COUNTRY, AFTER_DONE, YEARS, 1, today, null));
        list.add(make("filters-country-k2k5", "Замена К2, К5 на даче", COUNTRY, CALENDAR, MONTHS, 6, earlier(april, next(today, 10, 20)), null));
        list.add(make("filters-country-k7m", "Замена К7М на даче", COUNTRY, CALENDAR, YEARS, 1, april, null));
        list.add(make("filters-country-k0", "Замена мембраны К0 на даче", COUNTRY, CALENDAR, YEARS, 2, april, null));
        list.add(make("filters-country-service", "Выполнить техобслуживание фильтров на даче", COUNTRY, CALENDAR, DAYS, 180, next(today, 3, 1), null));
        list.add(make("filters-home-k7m", "Замена К7М в квартире", HOME, CALENDAR, YEARS, 1, july, null));
        list.add(make("filters-home-k2k5", "Замена К2, К5 в квартире", HOME, CALENDAR, MONTHS, 6, earlier(july, next(today, 1, 20)), null));
        list.add(make("filters-home-k0", "Замена мембраны К0 в квартире", HOME, CALENDAR, YEARS, 2, july, null));
        list.add(make("visit", "Навестить маму", Task.ANYWHERE, AFTER_DONE, DAYS, 30, today, null));
        list.add(make("pitcher", "Поменять фильтр в кувшине Аквафор у мамы", Task.ANYWHERE, AFTER_DONE, MONTHS, 4, today, null));
        list.add(make("budget", "Заполнить доходы и расходы", Task.ANYWHERE, CALENDAR, MONTHS, 1, today.withDayOfMonth(5), null));
        list.add(make("irrigator", "Зарядить ирригатор", HOME, AFTER_DONE, DAYS, 5, today, null));
        list.add(make("wash", "Помыться с мочалкой", HOME, AFTER_DONE, DAYS, 3, today, null));
        return List.copyOf(list);
    }

    private static Trigger make(String id, String title, String place, Trigger.Mode mode,
                                Trigger.Unit unit, int interval, LocalDate start, Integer deadline) {
        return new Trigger(UUID.nameUUIDFromBytes(("obstrack/default/" + id).getBytes(StandardCharsets.UTF_8)),
                title, place, mode, unit, interval, start, deadline);
    }

    private static LocalDate next(LocalDate today, int month, int day) {
        LocalDate date = LocalDate.of(today.getYear(), month, day);
        return date.isBefore(today) ? date.plusYears(1) : date;
    }

    private static LocalDate earlier(LocalDate left, LocalDate right) {
        return left.isBefore(right) ? left : right;
    }
}
