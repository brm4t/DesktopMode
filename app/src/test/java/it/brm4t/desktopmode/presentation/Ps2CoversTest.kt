package it.brm4t.desktopmode.presentation

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class Ps2CoversTest {
    @Test
    fun codiceDelDiscoComeLoVuoleLArchivio() {
        assertEquals("SLES-50330", Ps2Covers.normalize("SLES-50330"))
        // Come sta scritto sul disco (SYSTEM.CNF): trattino basso e punto.
        assertEquals("SLUS-20002", Ps2Covers.normalize("SLUS_200.02"))
        assertEquals("SCES-53202", Ps2Covers.normalize(" sces-53202 "))
    }

    @Test
    fun nonUnCodice() {
        assertNull(Ps2Covers.normalize(""))
        assertNull(Ps2Covers.normalize("SLES-5033"))
        assertNull(Ps2Covers.normalize("../../etc"))
    }
}
