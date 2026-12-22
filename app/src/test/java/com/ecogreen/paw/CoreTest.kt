package com.ecogreen.paw

import com.ecogreen.paw.core.Calculator
import com.ecogreen.paw.core.Catalog
import com.ecogreen.paw.core.Knowledge
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class CoreTest {
    @Test fun calculatorPrecedence() {
        assertEquals(14.0, Calculator.eval("2+3*4").getOrThrow(), 1e-9)
        assertEquals(20.0, Calculator.eval("(2+3)*4").getOrThrow(), 1e-9)
        assertEquals(8.0, Calculator.eval("2^3").getOrThrow(), 1e-9)
        assertEquals(3.0, Calculator.eval("sqrt(9)").getOrThrow(), 1e-9)
        assertTrue(Calculator.eval("2+; rm -rf").isFailure)
        assertTrue(Calculator.eval("__import__('os')").isFailure)
    }

    @Test fun memoryEstimateGrowsWithContext() {
        val small = Catalog.estimatePeakBytes(1_000_000_000, 2048)
        val large = Catalog.estimatePeakBytes(1_000_000_000, 8192)
        assertTrue(large > small)
        assertTrue(small > 1_000_000_000)
    }

    @Test fun ragRetrievalFindsRelevantChunk() {
        Knowledge.clear()
        Knowledge.ingest("hemp.md", "Hempcrete is made from hemp hurd and lime binder. It insulates walls.")
        Knowledge.ingest("solar.md", "Photovoltaic leaves convert sunlight to electricity with MPPT controllers.")
        val hits = Knowledge.search("lime binder hemp walls", 2)
        assertTrue(hits.isNotEmpty())
        assertEquals("hemp.md", hits.first().chunk.doc)
        Knowledge.clear()
    }

    @Test fun chunkingOverlaps() {
        val chunks = Knowledge.chunkText("word ".repeat(600), size = 900, overlap = 150)
        assertTrue(chunks.size >= 3)
    }
}
