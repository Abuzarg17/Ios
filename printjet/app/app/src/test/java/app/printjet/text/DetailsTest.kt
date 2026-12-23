package app.printjet.text

import java.time.LocalDate
import java.time.LocalTime
import java.util.Locale
import org.junit.Assert.assertEquals
import org.junit.Test

/** Details found by rules, and what only looks like one. */
class DetailsTest {

    private fun find(text: String, kind: DetailKind, locale: Locale = Locale.UK) = Details.find(text, locale).filter { it.kind == kind }.map { it.value }

    @Test
    fun phoneNumbers() {
        assertEquals(listOf("+49 30 1234567", "030/123 45 67", "(555) 123-4567", "9876543210"), find("+49 30 1234567 or 030/123 45 67\nUS (555) 123-4567\nMobile: 9876543210", DetailKind.PHONE))
        assertEquals(emptyList<String>(), find("Order 123456789, total 1.234.567,00, 12.03.2026, 4711 0815, 2026-12-22 and 192.168.100.200", DetailKind.PHONE))
        assertEquals("the same one twice", 1, find("+49 30 1234567, Tel. +49 (30) 123-4567", DetailKind.PHONE).size)
    }

    @Test
    fun mailAndLinks() {
        val text = "Write to Ann.Lee@example.co.uk, see https://example.com/a?b=1. Or www.example.org, example.de/shop and not end.Next or a.b"
        assertEquals(listOf("Ann.Lee@example.co.uk"), find(text, DetailKind.EMAIL))
        assertEquals(listOf("https://example.com/a?b=1", "www.example.org", "example.de/shop"), find(text, DetailKind.LINK))
        assertEquals("https://www.example.org", Details.url("www.example.org"))
        assertEquals("HTTP://example.org", Details.url("HTTP://example.org"))
    }

    @Test
    fun bankAccountsWithRightCheckDigits() {
        assertEquals(listOf("DE89 3704 0044 0532 0130 00", "GB82WEST12345698765432"), find("IBAN: DE89 3704 0044 0532 0130 00 BIC COBADEFF\nGB82WEST12345698765432", DetailKind.IBAN))
        assertEquals("a wrong digit", emptyList<String>(), find("DE89 3704 0044 0532 0130 01", DetailKind.IBAN))
        assertEquals("no phone number in it", emptyList<String>(), find("DE89 3704 0044 0532 0130 00", DetailKind.PHONE))
    }

    @Test
    fun datesAndWhatTheyMean() {
        fun one(text: String, locale: Locale = Locale.UK) = Details.find(text, locale).single { it.kind == DetailKind.DATE }
        assertEquals(LocalDate.of(2026, 3, 4), one("on 04/03/2026").day)
        assertEquals(LocalDate.of(2026, 4, 3), one("on 04/03/2026", Locale.US).day)
        assertEquals("only one way is a date", LocalDate.of(2026, 3, 25), one("03/25/2026").day)
        assertEquals(LocalDate.of(2026, 12, 22), one("2026-12-22").day)
        assertEquals(LocalDate.of(2026, 3, 1), one("1. März 2026").day)
        assertEquals(LocalDate.of(2026, 3, 12), one("12th March 2026").day)
        assertEquals(LocalDate.of(2026, 3, 12), one("Mar 12, 2026").day)
        assertEquals(LocalDate.of(2026, 5, 3), one("3 de mayo de 2026").day)
        assertEquals("december, not de cember", LocalDate.of(2026, 12, 24), one("24 december 2026").day)
        assertEquals(LocalDate.of(2026, 12, 24), one("24. desember 2026").day)
        one("22.12.26 um 14:30 Uhr").let { assertEquals(LocalDate.of(2026, 12, 22) to LocalTime.of(14, 30), it.day to it.time) }
        assertEquals(LocalTime.of(14, 5), one("Dec 22, 2026 at 2:05 pm").time)
        assertEquals(emptyList<String>(), find("version 1.2.3.4, 31/02/2026, 99.99.2026, part 3 of 2026", DetailKind.DATE))
    }

    @Test
    fun addressesNeedAStreetAndATown() {
        assertEquals(listOf("Hauptstraße 12a, 10115 Berlin"), find("Ann Lee\nHauptstraße 12a\n10115 Berlin\nTel", DetailKind.ADDRESS))
        assertEquals(listOf("742 Evergreen Terrace, Springfield, IL 62704"), find("742 Evergreen Terrace, Springfield, IL 62704", DetailKind.ADDRESS))
        assertEquals(listOf("10 Downing Street, London SW1A 2AA"), find("10 Downing Street\nLondon SW1A 2AA", DetailKind.ADDRESS))
        assertEquals(listOf("12 MG Road, Bengaluru - 560001"), find("12 MG Road\nBengaluru - 560001", DetailKind.ADDRESS))
        assertEquals(emptyList<String>(), find("Total\n10115 Euro\nWe sold 12345 Pens", DetailKind.ADDRESS))
    }

    @Test
    fun linksCanBeginWithACapital() {
        assertEquals(listOf("Www.example.org", "HTTPS://EXAMPLE.COM/A", "EXAMPLE.DE"), find("Www.example.org or HTTPS://EXAMPLE.COM/A or EXAMPLE.DE", DetailKind.LINK))
        assertEquals("a space is missing", emptyList<String>(), find("We were here.It rained.", DetailKind.LINK))
    }

    @Test
    fun theyComeInTheOrderOfTheText() {
        assertEquals(listOf(DetailKind.DATE, DetailKind.EMAIL, DetailKind.PHONE), Details.find("1 May 2026, a@b.org, +44 20 7946 0000").map { it.kind })
        assertEquals(emptyList<Detail>(), Details.find("Nothing of the kind here."))
    }
}
