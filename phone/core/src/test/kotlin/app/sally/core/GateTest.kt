package app.sally.core

import app.sally.core.Gate.Risk
import kotlin.test.Test
import kotlin.test.assertContains
import kotlin.test.assertEquals

class GateTest {
    @Test
    fun `a job that only looks something up starts by itself`() {
        for (goal in listOf(
            "Find tomorrow's weather in Paris and tell me in two lines",
            "Please search the web for the newest Debian version",
            "List the files in my Downloads folder with their sizes",
            "What is the price of a new phone?",
            "can you check how much storage is free",
            "Summarise https://example.com/news",
            "Tell me the time of sunrise",
        )) assertEquals(emptyList(), Gate.risks(goal), goal)
    }

    @Test
    fun `it asks before a job that can't be taken back`() {
        for ((goal, risk) in listOf(
            "Send Ada a message that I'm late" to Risk.REACH,
            "Find Ada's number and text her hello" to Risk.REACH,
            "check my mail and reply to the lecturer" to Risk.REACH,
            "Post this on WhatsApp status" to Risk.REACH,
            "Tell Ada I'm coming" to Risk.REACH,
            "Buy 1 GB of data" to Risk.PAY,
            "Top up my airtime" to Risk.PAY,
            "Call Dad" to Risk.CALL,
            "DELETE the old screenshots" to Risk.DELETE,
            "Look for WhatsApp and uninstall it" to Risk.DELETE,
            "Install Firefox" to Risk.INSTALL,
            "Download the lecture slides" to Risk.INSTALL,
        )) assertContains(Gate.risks(goal), risk, goal)
    }

    @Test
    fun `it asks when it can't tell`() {
        for (goal in listOf("Sort out my phone", "Turn on dark mode", "Open Settings and switch Wi-Fi off", "WhatsApp")) {
            assertEquals(listOf(Risk.UNSURE), Gate.risks(goal), goal)
        }
    }

    @Test
    fun `it can show several reasons at once`() {
        assertEquals(listOf(Risk.PAY, Risk.REACH), Gate.risks("Buy a card and send it to Ada"))
    }

    @Test
    fun `the worker is told how far your answer reaches`() {
        assertContains(Gate.brief("Find a train", allowed = false), "only for reading")
        assertContains(Gate.brief("Text Ada hi", allowed = true), "allowed this job once")
    }
}
