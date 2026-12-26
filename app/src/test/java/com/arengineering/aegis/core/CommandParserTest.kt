package com.arengineering.aegis.core

import org.junit.Assert.assertEquals
import org.junit.Test

class CommandParserTest {
    @Test fun stripsWakeWord() {
        assertEquals("remember the keys", CommandParser.stripWakeWord("Aegis, remember the keys"))
        assertEquals("note this", CommandParser.stripWakeWord("hey aegis note this"))
    }

    @Test fun parsesRemember() {
        val cmd = CommandParser.parse("Aegis remember that the car is parked on level 2")
        assertEquals(CommandType.REMEMBER, cmd.type)
        assertEquals("the car is parked on level 2", cmd.text)
    }

    @Test fun parsesDelegate() {
        val cmd = CommandParser.parse("delegate check my email for invoices")
        assertEquals(CommandType.DELEGATE, cmd.type)
        assertEquals("check my email for invoices", cmd.text)
    }

    @Test fun parsesRemind() {
        val cmd = CommandParser.parse("remind me to call the dentist")
        assertEquals(CommandType.REMIND, cmd.type)
        assertEquals("call the dentist", cmd.text)
    }

    @Test fun unknownSpeechBecomesNote() {
        val cmd = CommandParser.parse("the meeting went well today")
        assertEquals(CommandType.NOTE, cmd.type)
    }

    @Test fun parsesAllDelegatePrefixes() {
        assertEquals(CommandType.DELEGATE, CommandParser.parse("ask my assistant to summarise this").type)
        assertEquals("summarise this", CommandParser.parse("ask my assistant to summarise this").text)
        assertEquals(CommandType.DELEGATE, CommandParser.parse("send task water the plants").type)
        assertEquals(CommandType.DELEGATE, CommandParser.parse("ok aegis, delegate ping the server").type)
    }

    @Test fun parsesNoteAndRemindVariants() {
        assertEquals(CommandType.NOTE, CommandParser.parse("note buy milk").type)
        assertEquals("buy milk", CommandParser.parse("note buy milk").text)
        assertEquals(CommandType.REMIND, CommandParser.parse("remind me about the flight").type)
    }

    @Test fun caseInsensitiveWakeWordAndPrefix() {
        val cmd = CommandParser.parse("AEGIS, REMEMBER THAT Keys Are Here")
        assertEquals(CommandType.REMEMBER, cmd.type)
        assertEquals("Keys Are Here", cmd.text)
    }

    @Test fun emptyAndWakeOnlyInput() {
        assertEquals(CommandType.NOTE, CommandParser.parse("").type)
        assertEquals("", CommandParser.parse("aegis").text)
    }

    @Test fun wakeWordInsideSentenceNotStripped() {
        assertEquals("tell aegis hello", CommandParser.stripWakeWord("tell aegis hello"))
    }
}
