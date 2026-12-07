package io.github.taskin26.baskonus

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class VendorGuideTest {
    private fun brand(name: String) = VendorGuide.forManufacturer(name)?.title?.substringBefore(':')

    @Test
    fun markaTaninir() {
        assertEquals("Xiaomi", brand("Xiaomi"))
        assertEquals("Samsung", brand("samsung"))
        assertEquals("Huawei / Honor", brand("HUAWEI"))
        assertEquals("Huawei / Honor", brand("HONOR"))
        assertEquals("Oppo / Realme / OnePlus", brand("realme"))
        assertEquals("Tecno / Infinix", brand("INFINIX"))
        assertNull(brand("Google"))
    }
}
