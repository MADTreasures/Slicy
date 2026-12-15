package io.github.madtreasures.slicy.printerlink

import javax.naming.ldap.LdapName
import org.junit.Assert.assertEquals
import org.junit.Test

class DistinguishedNameTest {
    /** What the JDK reads from the name. It is only there on a PC, which is why the app has its own parser. */
    private fun reference(name: String): List<Pair<String, String>> =
        LdapName(name).rdns.reversed().flatMap { rdn ->
            val attributes = rdn.toAttributes()
            attributes.iDs.toList().map { id -> id to attributes.get(id).get().toString() }
        }

    @Test
    fun printerCertificate() {
        val name = "CN=01P00A123456789,O=BBL Technologies Co.\\, Ltd,C=CN"
        assertEquals("01P00A123456789", DistinguishedName.commonName(name))
        assertEquals(
            listOf("CN" to "01P00A123456789", "O" to "BBL Technologies Co., Ltd", "C" to "CN"),
            DistinguishedName.attributes(name),
        )
    }

    @Test
    fun theMostSpecificCommonNameCounts() {
        assertEquals("printer", DistinguishedName.commonName("CN=printer,CN=users,DC=example,DC=org"))
        assertEquals("", DistinguishedName.commonName("O=No Name Ltd,C=GB"))
        assertEquals("", DistinguishedName.commonName(""))
        assertEquals("abc", DistinguishedName.commonName("cn=abc"))
    }

    @Test
    fun specialCharacters() {
        assertEquals("Sue, Grabbit and Runn", DistinguishedName.commonName("CN=Sue\\, Grabbit and Runn,C=GB"))
        assertEquals("Sue, Grabbit and Runn", DistinguishedName.commonName("CN=\"Sue, Grabbit and Runn\",C=GB"))
        assertEquals("a+b=c", DistinguishedName.commonName("CN=a\\+b\\=c"))
        assertEquals("Lučić", DistinguishedName.commonName("CN=Lu\\C4\\8Di\\C4\\87"))
        assertEquals("Größe 😀", DistinguishedName.commonName("CN=Größe 😀,C=DE"))
        assertEquals("J. Smith", DistinguishedName.commonName("OU=Sales+CN=J. Smith,O=Widget Inc.,C=US"))
    }

    @Test
    fun spacesAroundValues() {
        assertEquals("abc", DistinguishedName.commonName("CN= abc ,O=x"))
        assertEquals("abc ", DistinguishedName.commonName("CN=abc\\ ,O=x"))
        assertEquals(" abc", DistinguishedName.commonName("CN=\\ abc,O=x"))
        assertEquals("x", DistinguishedName.attributes("CN=abc, O=x")[1].second)
        assertEquals("O", DistinguishedName.attributes("CN=abc, O=x")[1].first)
    }

    @Test
    fun brokenNamesDoNotThrow() {
        assertEquals("", DistinguishedName.commonName("CN"))
        assertEquals("", DistinguishedName.commonName(",,,"))
        assertEquals("a\\", DistinguishedName.commonName("CN=a\\"))
        assertEquals("open", DistinguishedName.commonName("CN=\"open"))
        assertEquals("", DistinguishedName.commonName("=nothing"))
    }

    @Test
    fun sameResultAsTheJdk() {
        val names = listOf(
            "CN=01P00A123456789,O=BBL Technologies Co.\\, Ltd,C=CN",
            "CN=Steve Kille,O=Isode Limited,C=GB",
            "CN=L. Eagle,O=Sue\\, Grabbit and Runn,C=GB",
            "CN=Before\\0DAfter,O=Test,C=GB",
            "SN=Lu\\C4\\8Di\\C4\\87",
            "CN=a\\+b\\=c\\<d\\>e\\#f\\;g,O=\"quoted, value\"",
            "CN=abc\\ ,O=x",
            "CN=BBL CA,O=BBL Technologies Co.\\, Ltd,C=CN",
        )
        for (name in names) {
            assertEquals(name, reference(name), DistinguishedName.attributes(name))
        }
        for (certificate in BblCa.certificates + TestData.certificate("test_printer.pem")) {
            val name = certificate.subjectX500Principal.name
            assertEquals(name, reference(name), DistinguishedName.attributes(name))
        }
    }
}
