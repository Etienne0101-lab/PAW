package com.ecogreen.paw

import com.ecogreen.paw.core.Calculator
import com.ecogreen.paw.core.Catalog
import com.ecogreen.paw.core.Knowledge
import com.ecogreen.paw.core.OpenRouter
import com.ecogreen.paw.core.RemoteModel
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

    @Test fun openRouterCatalogAndQuotaParse() {
        val models = OpenRouter.parseCatalog(
            """{"data":[{"id":"a/b:free","name":"B","context_length":131072,"pricing":{"prompt":"0","completion":"0"}},
                        {"id":"c/d","name":"D","context_length":200000,"pricing":{"prompt":"0.000003","completion":"0.000015"}}]}""")
        assertEquals(2, models.size)
        assertTrue(models[0].isFree)
        assertTrue(!models[1].isFree)
        assertEquals(3.0, models[1].promptPricePerM, 0.001)
        val q = OpenRouter.parseKeyInfo(
            """{"data":{"is_free_tier":true,"free_model_daily_requests":{"limit":50,"used":12}}}""")
        assertEquals(38, q?.dailyRemaining)
        assertEquals(true, q?.isFreeTier)
    }

    @Test fun gatewayFallbackDiscipline() {
        val catalog = listOf(
            RemoteModel("x/one:free", "One", 32768, 0.0, 0.0),
            RemoteModel("y/two:free", "Two", 32768, 0.0, 0.0),
            RemoteModel("z/paid", "Paid", 200000, 3.0, 15.0))
        // auto falls across the free pool only
        val auto = OpenRouter.candidates("auto", catalog, autoFree = true)
        assertTrue(auto.isNotEmpty() && auto.all { it.endsWith(":free") })
        // a named paid model is never silently swapped
        assertEquals(listOf("z/paid"), OpenRouter.candidates("z/paid", catalog, autoFree = true))
        // :free with fallback off stays single
        assertEquals(listOf("x/one:free"), OpenRouter.candidates("x/one:free", catalog, autoFree = false))
    }
}
