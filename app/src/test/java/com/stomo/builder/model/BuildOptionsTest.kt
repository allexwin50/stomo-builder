package com.stomo.builder.model

import org.junit.Assert.assertThrows
import org.junit.Test

class BuildOptionsTest {
    @Test
    fun erofsCompressionLevelMustBeWithinSupportedRange() {
        assertThrows(IllegalArgumentException::class.java) {
            BuildOptions(erofsLevel = -1)
        }
        assertThrows(IllegalArgumentException::class.java) {
            BuildOptions(erofsLevel = 10)
        }
    }
}
