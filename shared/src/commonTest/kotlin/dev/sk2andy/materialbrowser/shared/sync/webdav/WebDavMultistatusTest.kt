package dev.sk2andy.materialbrowser.shared.sync.webdav

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

class WebDavMultistatusTest {
    @Test
    fun propstatAcceptsHttp200AndOmittedStatusAndIgnoresNon200() {
        val xml = """
            <?xml version="1.0" encoding="utf-8"?>
            <d:multistatus xmlns:d="DAV:">
                <d:response>
                    <d:href>/dav/Vola/devices/dev1.json</d:href>
                    <d:propstat>
                        <d:prop>
                            <d:resourcetype><d:collection/></d:resourcetype>
                            <d:getetag>"stale-404"</d:getetag>
                        </d:prop>
                        <d:status>HTTP/1.1 404 Not Found</d:status>
                    </d:propstat>
                    <d:propstat>
                        <d:prop>
                            <d:resourcetype/>
                            <d:getetag>"etag-200"</d:getetag>
                        </d:prop>
                        <d:status>HTTP/1.1 200 OK</d:status>
                    </d:propstat>
                </d:response>
                <d:response>
                    <d:href>/dav/Vola/devices/dev2.json</d:href>
                    <d:propstat>
                        <d:prop>
                            <d:getetag>"only-404"</d:getetag>
                        </d:prop>
                        <d:status>HTTP/1.1 404 Not Found</d:status>
                    </d:propstat>
                </d:response>
                <d:response>
                    <d:href>/dav/Vola/devices/folder/</d:href>
                    <d:propstat>
                        <d:prop>
                            <d:resourcetype><d:collection/></d:resourcetype>
                            <d:getetag>"etag-omitted"</d:getetag>
                        </d:prop>
                    </d:propstat>
                </d:response>
            </d:multistatus>
        """.trimIndent()

        assertEquals(
            listOf(
                WebDavResource("dev1.json", "\"etag-200\"", isCollection = false),
                WebDavResource("dev2.json", null, isCollection = false),
                WebDavResource("folder", "\"etag-omitted\"", isCollection = true),
            ),
            WebDavMultistatus.parse(xml),
        )
    }

    @Test
    fun xmlCommentsAreStrippedAndUnclosedCommentsRejected() {
        val xml = """
            <?xml version="1.0"?>
            <d:multistatus xmlns:d="DAV:">
                <!-- <d:response><d:href>/fake</d:href><d:propstat><d:prop><d:collection/></d:prop></d:propstat></d:response> -->
                <d:response>
                    <d:href>/dav/Vola/devices/real.json</d:href>
                    <!-- <d:getetag>"commented"</d:getetag> -->
                    <d:propstat>
                        <d:prop><!-- <d:collection/> --><d:getetag>"real"</d:getetag></d:prop>
                        <d:status>HTTP/1.1 200 OK</d:status>
                    </d:propstat>
                </d:response>
            </d:multistatus>
        """.trimIndent()

        assertEquals(
            listOf(WebDavResource("real.json", "\"real\"", isCollection = false)),
            WebDavMultistatus.parse(xml),
        )
        assertNull(WebDavMultistatus.parse("<d:multistatus><!-- unclosed</d:multistatus>"))
    }

    @Test
    fun cdataIsUnwrappedWithoutInterpretingInnerTags() {
        val xml = """
            <?xml version="1.0"?>
            <d:multistatus xmlns:d="DAV:">
                <d:response>
                    <d:href><![CDATA[/dav/Vola/devices/cdata.json]]></d:href>
                    <d:propstat>
                        <d:prop>
                            <d:getetag><![CDATA["tag-1&2"]]></d:getetag>
                            <d:displayname><![CDATA[<d:collection/>]]></d:displayname>
                        </d:prop>
                        <d:status>HTTP/1.1 200 OK</d:status>
                    </d:propstat>
                </d:response>
            </d:multistatus>
        """.trimIndent()

        assertEquals(
            listOf(WebDavResource("cdata.json", "\"tag-1&2\"", isCollection = false)),
            WebDavMultistatus.parse(xml),
        )
        assertNull(WebDavMultistatus.parse("<d:multistatus><![CDATA[unclosed</d:multistatus>"))
    }

    @Test
    fun hrefPercentDecodingPreservesEncodedSlashesAndRejectsMalformedEscapes() {
        val xml = """
            <?xml version="1.0"?>
            <d:multistatus xmlns:d="DAV:">
                <d:response><d:href>/dav/My%20Files/%D0%9F%D0%B0%D0%BF%D0%BA%D0%B0/</d:href><d:propstat><d:prop><d:resourcetype><d:collection/></d:resourcetype></d:prop></d:propstat></d:response>
                <d:response><d:href>/dav/Vola/devices/a%2Fb.json</d:href><d:propstat><d:prop><d:getetag>"1"</d:getetag></d:prop></d:propstat></d:response>
                <d:response><d:href>/dav/Vola/devices/bad%ZZ.json</d:href><d:propstat><d:prop><d:getetag>"2"</d:getetag></d:prop></d:propstat></d:response>
                <d:response><d:href>/dav/Vola/devices/ctrl%00.json</d:href><d:propstat><d:prop><d:getetag>"3"</d:getetag></d:prop></d:propstat></d:response>
            </d:multistatus>
        """.trimIndent()

        assertEquals(
            listOf(
                WebDavResource("Папка", null, isCollection = true),
                WebDavResource("a/b.json", "\"1\"", isCollection = false),
            ),
            WebDavMultistatus.parse(xml),
        )
    }

    @Test
    fun selfClosingTagsWithSpaceAndExactCollectionTagAreHandled() {
        val xml = """
            <?xml version="1.0"?>
            <d:multistatus xmlns:d="DAV:" xmlns:x="http://example.com/ns">
                <d:response>
                    <d:href>/dav/Vola/devices/item.json</d:href>
                    <d:propstat />
                    <d:propstat>
                        <d:prop>
                            <d:getetag />
                            <x:collection-id>not-a-collection</x:collection-id>
                        </d:prop>
                        <d:status>HTTP/1.1 200 OK</d:status>
                    </d:propstat>
                    <d:propstat>
                        <d:prop>
                            <d:getetag>"real-tag"</d:getetag>
                        </d:prop>
                        <d:status>HTTP/1.1 200 OK</d:status>
                    </d:propstat>
                </d:response>
                <d:response>
                    <d:href>/dav/Vola/devices/dir/</d:href>
                    <d:propstat>
                        <d:prop>
                            <d:resourcetype><d:collection /></d:resourcetype>
                        </d:prop>
                        <d:status>HTTP/1.1 200 OK</d:status>
                    </d:propstat>
                </d:response>
            </d:multistatus>
        """.trimIndent()

        assertEquals(
            listOf(
                WebDavResource("item.json", "\"real-tag\"", isCollection = false),
                WebDavResource("dir", null, isCollection = true),
            ),
            WebDavMultistatus.parse(xml),
        )
    }

    @Test
    fun propInnerStatusAndNestedPropstatDoNotMaskOuter404Status() {
        val xml = """
            <?xml version="1.0"?>
            <d:multistatus xmlns:d="DAV:" xmlns:oc="http://owncloud.org/ns">
                <d:response>
                    <d:href>/dav/Vola/devices/masked.json</d:href>
                    <d:propstat>
                        <d:prop>
                            <oc:status>200</oc:status>
                            <d:propstat><d:status>HTTP/1.1 200 OK</d:status></d:propstat>
                            <d:resourcetype><d:collection/></d:resourcetype>
                            <d:getetag>"from-404"</d:getetag>
                        </d:prop>
                        <d:status>HTTP/1.1 404 Not Found</d:status>
                    </d:propstat>
                    <d:propstat>
                        <d:prop>
                            <d:getetag>"from-200"</d:getetag>
                        </d:prop>
                        <d:status>HTTP/1.1 200 OK</d:status>
                    </d:propstat>
                </d:response>
            </d:multistatus>
        """.trimIndent()

        assertEquals(
            listOf(WebDavResource("masked.json", "\"from-200\"", isCollection = false)),
            WebDavMultistatus.parse(xml),
        )
    }
}
