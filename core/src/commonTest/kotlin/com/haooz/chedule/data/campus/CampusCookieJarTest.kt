package com.haooz.chedule.data.campus

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertTrue
import kotlinx.coroutines.test.runTest

class CampusCookieJarTest {

    @Test
    fun sameCookieNameOnDifferentHostsDoesNotLeakAcrossPlatforms() = runTest {
        val jar = CampusCookieJar()
        val now = 1_800_000_000_000L
        jar.absorb(listOf("JSESSIONID=electricity; Path=/xysf; HttpOnly"), "https://szcw.hue.edu.cn/xysf/caslogin.aspx", now)
        jar.absorb(listOf("JSESSIONID=jwxt; Path=/"), "https://jwxt.hue.edu.cn/sso.jsp", now)
        jar.absorb(listOf("SESSION=cas; Path=/cas/; Secure; HttpOnly"), "https://sso.hue.edu.cn/cas/login", now)

        assertEquals("JSESSIONID=electricity", jar.header("https://szcw.hue.edu.cn/xysf/aAppPage/index.aspx/GetRechargeInfo"))
        assertEquals("JSESSIONID=jwxt", jar.header("https://jwxt.hue.edu.cn/sso.jsp?x=1"))
        assertEquals("SESSION=cas", jar.header("https://sso.hue.edu.cn/cas/login"))
        assertEquals("", jar.header("https://evil.example.com/"))
    }

    @Test
    fun domainCookieHonoursParentDomainPathAndSecure() = runTest {
        val jar = CampusCookieJar()
        jar.absorb(listOf("CASTGC=tgt-1; Domain=.hue.edu.cn; Path=/cas/; Secure"), "https://sso.hue.edu.cn/cas/login", 1L)
        assertEquals("CASTGC=tgt-1", jar.header("https://sso.hue.edu.cn/cas/login"))
        assertEquals("CASTGC=tgt-1", jar.header("https://rz.hue.edu.cn/cas/x"))
        assertEquals("", jar.header("https://sso.hue.edu.cn/gate/other"))
        assertEquals("", jar.header("http://sso.hue.edu.cn/cas/login"))
        assertEquals("", jar.header("https://evil-example.com/cas/login"))
    }

    @Test
    fun absorbHonoursDomainMismatchAndDeletion() = runTest {
        val jar = CampusCookieJar()
        val now = 1_800_000_000_000L
        jar.absorb(listOf("a=1; Path=/; Domain=hue.edu.cn"), "https://szcw.hue.edu.cn/xysf/index", now)
        jar.absorb(listOf("b=2; Domain=other.example; Path=/"), "https://szcw.hue.edu.cn/xysf/index", now)
        assertEquals("a=1", jar.header("https://szcw.hue.edu.cn/xysf/x"))
        assertEquals("", jar.header("https://other.example/"))
        // Max-Age=0 deletes a cookie with the same name/domain/path
        jar.absorb(listOf("a=deleted; Max-Age=0; Path=/; Domain=hue.edu.cn"), "https://szcw.hue.edu.cn/xysf/index", now + 1000)
        assertEquals("", jar.header("https://szcw.hue.edu.cn/xysf/x"))
    }

    @Test
    fun maxAgeAndExpiresFilterExpiredCookies() = runTest {
        val jar = CampusCookieJar()
        val realNow = kotlin.time.Clock.System.now().toEpochMilliseconds()
        // 两分钟前就过期的 Max-Age=60：不再下发
        jar.absorb(listOf("expired=1; Max-Age=60"), "https://szcw.hue.edu.cn/", realNow - 120_000L)
        jar.absorb(listOf("alive=1; Max-Age=600"), "https://szcw.hue.edu.cn/", realNow)
        jar.absorb(listOf("old=deleted; Expires=Thu, 01 Jan 1970 00:00:00 GMT"), "https://szcw.hue.edu.cn/", realNow)
        jar.absorb(listOf("future=1; Expires=Wed, 21 Oct 2099 07:28:00 GMT"), "https://szcw.hue.edu.cn/", realNow)
        val header = jar.header("https://szcw.hue.edu.cn/x")
        assertFalse(header.contains("expired="))
        assertTrue(header.contains("alive=1"))
        assertFalse(header.contains("old="))
        assertTrue(header.contains("future=1"))
    }

    @Test
    fun manualCookieHeaderIsInjectedOnlyForItsOwnHost() = runTest {
        val jar = CampusCookieJar()
        jar.injectFromHeader("ASP.NET_SessionId=abc; .AspNetCore.Cookies=xyz", "https://szcw.hue.edu.cn/xysf/aAppPage/index.aspx?type=1")
        val header = jar.header("https://szcw.hue.edu.cn/xysf/aAppPage/index.aspx/GetRechargeInfo")
        assertTrue(header.contains("ASP.NET_SessionId=abc"))
        assertTrue(header.contains(".AspNetCore.Cookies=xyz"))
        assertEquals("", jar.header("https://jwxt.hue.edu.cn/sso.jsp"))
    }

    @Test
    fun parseCookieDateRfc1123() {
        val parsed = CampusCookieJar.parseCookieDate("Wed, 21 Oct 2015 07:28:00 GMT")
        assertNotNull(parsed)
        assertEquals(1445412480000L, parsed)
    }
}
