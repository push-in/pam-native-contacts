package dev.pam.contacts

import android.provider.ContactsContract.CommonDataKinds.Email
import android.provider.ContactsContract.CommonDataKinds.Phone
import android.provider.ContactsContract.CommonDataKinds.StructuredName
import android.provider.ContactsContract.Contacts
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class ContactPickerTest {
    @Test
    fun parsesTheWireFieldsInOrderOnce() {
        val request = PickRequest.parse("phoneNumbers,name,phoneNumbers", multiple = true)

        assertEquals(listOf(PickField.PHONE_NUMBERS, PickField.NAME), request.fields.toList())
        assertTrue(request.multiple)
    }

    @Test
    fun rejectsUnknownOrMissingFields() {
        assertThrows(IllegalArgumentException::class.java) { PickRequest.parse("name,photo", false) }
        assertThrows(IllegalArgumentException::class.java) { PickRequest.parse("", false) }
    }

    @Test
    fun requestsTheDataKindsOfTheFields() {
        assertEquals(
            listOf(StructuredName.CONTENT_ITEM_TYPE, Phone.CONTENT_ITEM_TYPE, Email.CONTENT_ITEM_TYPE),
            PickRequest.parse("name,phoneNumbers,emailAddresses", false).fields.map(PickField::mimeType),
        )
    }

    @Test
    fun legacyPickerTypeFollowsTheOneValueItCanReturn() {
        assertEquals(Contacts.CONTENT_TYPE, PickRequest.parse("name", false).legacyType)
        assertEquals(Phone.CONTENT_TYPE, PickRequest.parse("name,phoneNumbers", false).legacyType)
        assertEquals(Email.CONTENT_TYPE, PickRequest.parse("emailAddresses", false).legacyType)
        val both = PickRequest.parse("phoneNumbers,emailAddresses", false)
        val error = assertThrows(IllegalArgumentException::class.java) { both.legacyType }
        assertTrue(error.message!!.contains("not both"))
    }

    @Test
    fun groupsRowsByContactInPickerOrderWithOnlyTheRequestedFields() {
        val rows = listOf(
            PickedRow("9", Phone.CONTENT_ITEM_TYPE, "+55 11 90000-0009"),
            PickedRow("3", StructuredName.CONTENT_ITEM_TYPE, "Ada Lovelace", "Ada", "Lovelace"),
            PickedRow("3", Email.CONTENT_ITEM_TYPE, "ada@example.test"),
            PickedRow("3", Phone.CONTENT_ITEM_TYPE, "+55 11 90000-0003"),
            PickedRow("3", Phone.CONTENT_ITEM_TYPE, "+55 11 90000-0003"),
            PickedRow("3", Phone.CONTENT_ITEM_TYPE, " "),
            PickedRow("9", StructuredName.CONTENT_ITEM_TYPE, "Grace Hopper", "Grace", "Hopper"),
        )

        val items = pickedItems(rows, setOf(PickField.NAME, PickField.PHONE_NUMBERS))

        assertEquals(2, items.length())
        val grace = items.getJSONObject(0)
        assertEquals("9", grace.getString("id"))
        assertEquals("Grace Hopper", grace.getString("displayName"))
        assertEquals("Grace", grace.getString("givenName"))
        assertEquals("Hopper", grace.getString("familyName"))
        assertEquals("[\"+55 11 90000-0009\"]", grace.getJSONArray("phoneNumbers").toString())
        val ada = items.getJSONObject(1)
        assertEquals("[\"+55 11 90000-0003\"]", ada.getJSONArray("phoneNumbers").toString())
        assertEquals(0, ada.getJSONArray("emailAddresses").length())
    }

    @Test
    fun aFieldThatWasNotRequestedStaysEmpty() {
        // A grant may carry more rows than were asked for: a phone row must not leak into the answer.
        val rows = listOf(
            PickedRow("3", StructuredName.CONTENT_ITEM_TYPE, "Ada Lovelace", "Ada", "Lovelace"),
            PickedRow("3", Phone.CONTENT_ITEM_TYPE, "+55 11 90000-0003"),
            PickedRow("3", Email.CONTENT_ITEM_TYPE, "ada@example.test"),
        )

        val ada = pickedItems(rows, setOf(PickField.EMAIL_ADDRESSES)).getJSONObject(0)

        assertEquals("", ada.getString("displayName"))
        assertEquals("", ada.getString("givenName"))
        assertEquals("[\"ada@example.test\"]", ada.getJSONArray("emailAddresses").toString())
        assertFalse(ada.getJSONArray("phoneNumbers").length() > 0)
    }

    @Test
    fun noRowsIsAnEmptyList() {
        assertEquals("[]", pickedItems(emptyList(), setOf(PickField.NAME)).toString())
    }

    @Test
    fun readsOnlyContactsProviderResults() {
        assertTrue(pickedUriAllowed("content", "com.android.contacts.picker.sessions", system = true))
        assertTrue(pickedUriAllowed("content", "com.android.contacts", system = false))
        // Another app answering the implicit intent names a provider of this app.
        assertFalse(pickedUriAllowed("content", "com.example.app.fileprovider", system = false))
        assertFalse(pickedUriAllowed("content", "com.example.app.fileprovider", system = true))
        // Each path accepts only its own provider.
        assertFalse(pickedUriAllowed("content", "com.android.contacts", system = true))
        assertFalse(pickedUriAllowed("content", "com.android.contacts.picker.sessions", system = false))
        assertFalse(pickedUriAllowed("file", "com.android.contacts", system = false))
        assertFalse(pickedUriAllowed(null, null, system = false))
    }
}
