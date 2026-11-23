package com.pddhelper.autoswipe.compat

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class VendorGuideTest {
    @Test
    fun detectsCommonBrands() {
        assertEquals(Vendor.XIAOMI, VendorDetector.detect("Xiaomi", "Redmi"))
        assertEquals(Vendor.XIAOMI, VendorDetector.detect("Xiaomi", "POCO"))
        assertEquals(Vendor.HUAWEI, VendorDetector.detect("HUAWEI", "HUAWEI"))
        assertEquals(Vendor.HUAWEI, VendorDetector.detect("HONOR", "HONOR"))
        assertEquals(Vendor.OPPO, VendorDetector.detect("OPPO", "OPPO"))
        assertEquals(Vendor.OPPO, VendorDetector.detect("OnePlus", "OnePlus"))
        assertEquals(Vendor.OPPO, VendorDetector.detect("realme", "realme"))
        assertEquals(Vendor.VIVO, VendorDetector.detect("vivo", "vivo"))
        assertEquals(Vendor.VIVO, VendorDetector.detect("vivo", "iQOO"))
        assertEquals(Vendor.SAMSUNG, VendorDetector.detect("samsung", "samsung"))
    }

    @Test
    fun brandFieldAloneIsEnough() {
        // 部分刷机/海外版 MANUFACTURER 与品牌不一致
        assertEquals(Vendor.XIAOMI, VendorDetector.detect("unknown", "Redmi"))
        assertEquals(Vendor.OPPO, VendorDetector.detect(null, "realme"))
    }

    @Test
    fun unknownFallsBackToGeneric() {
        assertEquals(Vendor.OTHER, VendorDetector.detect("Google", "google"))
        assertEquals(Vendor.OTHER, VendorDetector.detect(null, null))
        assertEquals(Vendor.OTHER, VendorDetector.detect("", ""))
    }

    @Test
    fun everyVendorHasCompleteGuide() {
        for (g in VendorGuides.all) {
            val kinds = g.steps.map { it.kind }
            assertTrue("${g.vendor} 缺自启动步骤", StepKind.AUTOSTART in kinds)
            assertTrue("${g.vendor} 缺电池步骤", StepKind.BATTERY in kinds)
            assertTrue("${g.vendor} 缺锁定步骤", StepKind.LOCK_TASK in kinds)
            g.steps.forEach { s ->
                assertTrue(s.title.isNotBlank())
                assertTrue("${g.vendor}/${s.title} 必须有文字路径作为兜底", s.path.isNotBlank())
                s.targets.forEach { t ->
                    assertTrue(t.pkg.isNotBlank() && t.cls.contains('.'))
                }
            }
        }
    }

    @Test
    fun lockStepIsManualOnlyAndGenericHasNoDirectJump() {
        VendorGuides.all.forEach { g -> g.steps.filter { it.kind == StepKind.LOCK_TASK }.forEach { assertTrue(it.targets.isEmpty()) } }
        assertTrue(VendorGuides.forVendor(Vendor.OTHER).steps.all { it.targets.isEmpty() })
    }

    @Test
    fun majorChineseVendorsHaveDirectTargets() {
        listOf(Vendor.XIAOMI, Vendor.HUAWEI, Vendor.OPPO, Vendor.VIVO, Vendor.SAMSUNG).forEach {
            assertTrue("$it 至少一步可直达", VendorGuides.forVendor(it).steps.any { s -> s.targets.isNotEmpty() })
        }
    }
}
