package com.alphaaiservice.voicemint.core

import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Test

class ManifestTest {
    /** This SDK implements protocol 1: a vectors copy for another version must fail loudly. */
    @Test
    fun vectorsAreProtocol1() {
        assertEquals(PROTOCOL_VERSION, Vectors.load("manifest.json")["protocol"]!!.jsonPrimitive.int)
    }
}
