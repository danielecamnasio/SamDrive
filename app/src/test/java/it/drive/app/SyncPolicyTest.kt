package it.drive.app

import org.junit.Test
import org.junit.Assert.*

class SyncPolicyTest {
    private val gb=SyncPolicy.GB
    @Test fun quotaCountsPendingAndExistingFiles(){
        assertEquals(2*gb,SyncPolicy.remaining(5*gb,3*gb))
        assertEquals(3*gb,SyncPolicy.remaining(5*gb,3*gb,gb))
        assertEquals(0L,SyncPolicy.remaining(gb,3*gb))
        assertEquals(Long.MAX_VALUE-3*gb,SyncPolicy.remaining(Long.MAX_VALUE,3*gb))
        assertEquals(gb,SyncPolicy.remaining(gb,gb,2*gb))
    }
    @Test fun unlimitedQuotaStillPreservesFreeSpace(){
        assertFalse(SyncPolicy.hasSpace(gb,0))
        assertTrue(SyncPolicy.hasSpace(3*gb,gb))
        assertFalse(SyncPolicy.hasSpace(3*gb,gb+1))
        assertFalse(SyncPolicy.hasSpace(3*gb,-1))
        assertTrue(SyncPolicy.hasSpace(2*gb,0))
    }
    @Test fun mimeValidationRejectsHeaderInjection(){
        assertTrue(SyncPolicy.validMime("application/pdf"))
        assertTrue(SyncPolicy.validMime("application/vnd.openxmlformats-officedocument.wordprocessingml.document"))
        assertTrue(SyncPolicy.validMime("image/svg+xml"))
        assertFalse(SyncPolicy.validMime("text/plain\r\nX-Injected: yes"))
        assertFalse(SyncPolicy.validMime("text/plain; charset=UTF-8"))
        assertFalse(SyncPolicy.validMime(""))
    }
    @Test fun binaryReplacementRequiresUnchangedEditableOriginal(){
        val m="application/pdf"
        assertTrue(SyncPolicy.mayReplace("7","7",false,true,m,m,false))
        assertFalse(SyncPolicy.mayReplace("7","8",false,true,m,m,false))
        assertFalse(SyncPolicy.mayReplace("","",false,true,m,m,false))
        assertFalse(SyncPolicy.mayReplace("7","7",true,true,m,m,false))
        assertFalse(SyncPolicy.mayReplace("7","7",false,false,m,m,false))
        assertFalse(SyncPolicy.mayReplace("7","7",false,true,m,"image/png",false))
    }
    @Test fun nativeReplacementRequiresConsentAndMatchingOfficeFormat(){
        val types=listOf("document","spreadsheet","presentation")
        for(type in types){
            val native="application/vnd.google-apps."+type
            val office=SyncPolicy.nativeExportMime(native)!!
            assertTrue(SyncPolicy.mayReplace("4","4",false,true,native,office,true))
            assertFalse(SyncPolicy.mayReplace("4","4",false,true,native,office,false))
            assertFalse(SyncPolicy.mayReplace("4","5",false,true,native,office,true))
            assertFalse(SyncPolicy.mayReplace("4","4",false,true,native,"application/pdf",true))
        }
        assertNull(SyncPolicy.nativeExportMime("application/vnd.google-apps.drawing"))
    }
}
