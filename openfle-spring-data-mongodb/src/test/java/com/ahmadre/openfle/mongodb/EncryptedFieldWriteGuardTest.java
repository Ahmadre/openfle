/*
 * Copyright (c) 2026 - Rebar Ahmad
 * SPDX-License-Identifier: MIT
 */
package com.ahmadre.openfle.mongodb;

import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.ahmadre.openfle.core.format.Envelope;
import com.ahmadre.openfle.mongodb.sample.Account;
import com.ahmadre.openfle.mongodb.querysample.Member;
import com.ahmadre.openfle.mongodb.sample.Patient;
import java.util.List;
import org.bson.BsonBinary;
import org.bson.BsonDocument;
import org.bson.BsonRegularExpression;
import org.junit.jupiter.api.Test;

class EncryptedFieldWriteGuardTest {

    private static final String BIN = "{'$binary': {'base64': 'AQID', 'subType': '80'}}";

    private final EncryptedFieldWriteGuard guard = new EncryptedFieldWriteGuard(
            () -> new EncryptedFieldScanner().scan(EncryptedFieldScannerTest.context(Account.class,
                    EncryptedFieldScannerTest.Holder.class)));

    @Test
    void set_ofAnEncryptedFieldToAnythingButAnOpenFleValueOrNull_isRefused_namingTheField_notTheValue() {
        for (String value : List.of("'Plain-4711'", "1", "1234", "true", "false", "2.5", "{'a': 1}", "['x']",
                "{'$binary': {'base64': 'AQID', 'subType': '00'}}")) {
            assertThatThrownBy(() -> update("{'$set': {'secret': " + value + "}}"))
                    .as(value).isInstanceOf(UnencryptedWriteException.class)
                    .hasMessageContaining("accounts").hasMessageContaining("secret")
                    .hasMessageNotContaining("Plain-4711");
        }
        assertThatThrownBy(() -> update("{'$setOnInsert': {'secret': 'x'}}"))
                .isInstanceOf(UnencryptedWriteException.class);
        assertThatThrownBy(() -> update("{'$max': {'secret': 'x'}}")).isInstanceOf(UnencryptedWriteException.class);
    }

    @Test
    void set_ofAnOpenFleValueOrNull_andUnset_pass() {
        assertThatCode(() -> update("{'$set': {'secret': " + BIN + ", 'blob': null}}")).doesNotThrowAnyException();
        assertThatCode(() -> update("{'$unset': {'secret': 1, 'blob': ''}}")).doesNotThrowAnyException();
        assertThatCode(() -> update("{'$set': {'name': 'x'}, '$inc': {'count': 1}}")).doesNotThrowAnyException();
        assertThatCode(() -> guard.checkUpdate("others", doc("{'$set': {'secret': 'x'}}")))
                .doesNotThrowAnyException();
    }

    @Test
    void set_ofAParentDocument_looksAtTheEncryptedFieldsInside() {
        assertThatThrownBy(() -> update("{'$set': {'profile': {'note': 'x'}}}"))
                .isInstanceOf(UnencryptedWriteException.class).hasMessageContaining("profile.note");
        assertThatThrownBy(() -> update("{'$set': {'devices': [{'token': " + BIN + "}, {'token': 'x'}]}}"))
                .isInstanceOf(UnencryptedWriteException.class).hasMessageContaining("devices.token");
        assertThatCode(() -> update("{'$set': {'profile': {'note': " + BIN + "}, 'devices': [{'name': 'n'}]}}"))
                .doesNotThrowAnyException();
        assertThatCode(() -> update("{'$set': {'profile': 'not a document'}}")).doesNotThrowAnyException();
    }

    @Test
    void set_throughArrayPositionsAndMapKeys_isRefused() {
        for (String path : List.of("devices.0.token", "devices.$.token", "devices.$[].token", "devices.$[d].token",
                "byName.alice.token", "byName.0.token")) {
            String collection = path.startsWith("byName") ? "holders" : "accounts";
            assertThatThrownBy(() -> guard.checkUpdate(collection, doc("{'$set': {'" + path + "': 'x'}}")))
                    .as(path).isInstanceOf(UnencryptedWriteException.class);
        }
        assertThatThrownBy(() -> guard.checkUpdate("holders", doc("{'$set': {'byName': {'a': {'token': 'x'}}}}")))
                .isInstanceOf(UnencryptedWriteException.class);
        assertThatThrownBy(() -> update("{'$set': {'devices.$': {'token': 'x'}}}"))
                .isInstanceOf(UnencryptedWriteException.class);
    }

    @Test
    void writingInsideAnEncryptedValue_isRefused() {
        assertThatThrownBy(() -> update("{'$set': {'secret.inner': " + BIN + "}}"))
                .isInstanceOf(UnencryptedWriteException.class);
        assertThatThrownBy(() -> update("{'$push': {'secret': " + BIN + "}}"))
                .isInstanceOf(UnencryptedWriteException.class);
    }

    @Test
    void push_andAddToSet_lookAtEveryElement() {
        assertThatThrownBy(() -> update("{'$push': {'devices': {'token': 'x'}}}"))
                .isInstanceOf(UnencryptedWriteException.class);
        assertThatThrownBy(() -> update("{'$addToSet': {'devices': {'$each': [{'token': " + BIN
                + "}, {'token': 'x'}]}}}")).isInstanceOf(UnencryptedWriteException.class);
        assertThatCode(() -> update("{'$push': {'devices': {'$each': [{'token': " + BIN + "}], '$slice': 5}}}"))
                .doesNotThrowAnyException();
    }

    @Test
    void numericOperators_andRenameOntoAnEncryptedField_areRefused() {
        for (String update : List.of("{'$inc': {'secret': 1}}", "{'$mul': {'secret': 2}}",
                "{'$currentDate': {'secret': true}}", "{'$bit': {'secret': {'and': 1}}}",
                "{'$rename': {'plain': 'secret'}}", "{'$rename': {'plain': 'profile'}}")) {
            assertThatThrownBy(() -> update(update)).as(update).isInstanceOf(UnencryptedWriteException.class);
        }
        assertThatCode(() -> update("{'$rename': {'old': 'name'}, '$pull': {'devices': {'name': 'x'}}}"))
                .doesNotThrowAnyException();
    }

    @Test
    void pull_andPullAll_compareTheFieldLikeAFilter() {
        for (String update : List.of("{'$pull': {'devices': {'token': 'x'}}}",
                "{'$pull': {'devices': {'token': {'$in': ['x']}}}}", "{'$pull': {'secret': 'x'}}",
                "{'$pullAll': {'devices': [{'token': 'x'}]}}", "{'$pullAll': {'secret': ['x']}}")) {
            assertThatThrownBy(() -> update(update)).as(update)
                    .isInstanceOf(EncryptedFieldNotQueryableException.class);
        }
        assertThatCode(() -> update("{'$pull': {'devices': {'token': " + BIN + "}}, '$pullAll': {'devices': [{'name':"
                + " 'n', 'token': null}]}, '$unset': {'secret': ''}, '$pop': {'devices': 1}}"))
                .doesNotThrowAnyException();
    }

    @Test
    void document_ofAnInsertOrReplacement_isCheckedAtEveryEncryptedPath() {
        assertThatThrownBy(() -> guard.checkDocument("accounts", doc("{'_id': 1, 'secret': 'x'}")))
                .isInstanceOf(UnencryptedWriteException.class);
        assertThatThrownBy(() -> guard.checkDocument("accounts",
                doc("{'_id': 1, 'devices': [{'token': " + BIN + "}, {'token': 'x'}]}")))
                .isInstanceOf(UnencryptedWriteException.class);
        assertThatThrownBy(() -> guard.checkDocument("holders", doc("{'byName': {'a': {'token': 'x'}}}")))
                .isInstanceOf(UnencryptedWriteException.class);
        assertThatCode(() -> guard.checkDocument("accounts", doc("{'_id': 1, 'secret': " + BIN
                + ", 'profile': {'note': null}, 'devices': [{'token': " + BIN + "}]}"))).doesNotThrowAnyException();
    }

    @Test
    void pipeline_mayOnlyUnsetOrSetOpenFleValues() {
        assertThatThrownBy(() -> pipeline("{'$set': {'secret': 'x'}}")).isInstanceOf(UnencryptedWriteException.class);
        assertThatThrownBy(() -> pipeline("{'$set': {'secret': '$other'}}"))
                .isInstanceOf(UnencryptedWriteException.class);
        assertThatThrownBy(() -> pipeline("{'$addFields': {'profile': '$copy'}}"))
                .isInstanceOf(UnencryptedWriteException.class);
        assertThatThrownBy(() -> pipeline("{'$set': {'profile': {'note': {'$concat': ['a', 'b']}}}}"))
                .isInstanceOf(UnencryptedWriteException.class);
        assertThatThrownBy(() -> pipeline("{'$project': {'secret': '$other'}}"))
                .isInstanceOf(UnencryptedWriteException.class);
        assertThatThrownBy(() -> pipeline("{'$replaceWith': {'secret': 'x'}}"))
                .isInstanceOf(UnencryptedWriteException.class);
        assertThatCode(() -> pipeline("{'$unset': 'secret'}")).doesNotThrowAnyException();
        assertThatCode(() -> pipeline("{'$project': {'secret': 1, 'blob': 0}}")).doesNotThrowAnyException();
        assertThatCode(() -> pipeline("{'$set': {'secret': {'$literal': " + BIN + "}, 'name': '$other'}}"))
                .doesNotThrowAnyException();
    }

    @Test
    void upsertFilter_isRefused_whenAnInsertWouldTakeAnUnencryptedValueForAnEncryptedFieldFromIt() {
        for (String filter : List.of("{'secret': 'plain'}", "{'secret': {'$eq': 'plain'}}",
                "{'$and': [{'_id': 1}, {'secret': 'plain'}]}", "{'$or': [{'secret': 'plain'}]}",
                "{'profile': {'note': 'plain'}}",
                "{'profile.note': 'plain'}", "{'devices.token': 'plain'}", "{'secret.inner': 1}")) {
            assertThatThrownBy(() -> guard.checkUpsertFilter("accounts", doc(filter))).as(filter)
                    .isInstanceOf(UnencryptedWriteException.class);
        }
        for (String filter : List.of("{'_id': 1, 'name': 'x'}", "{'secret': " + BIN + "}", "{'secret': null}",
                "{'secret': {'$exists': false}}", "{'secret.inner': {'$exists': false}}",
                "{'$or': [{'secret': 'x'}, {'name': 'y'}]}")) {
            assertThatCode(() -> guard.checkUpsertFilter("accounts", doc(filter))).as(filter)
                    .doesNotThrowAnyException();
        }
    }

    @Test
    void filter_throughAMapKeyOrWithADocumentOrList_withAnythingButAnOpenFleValue_isRefused_namingTheField_notTheValue() {
        var members = membersGuard();
        for (String filter : List.of("{'byKind.mobile.phone': 'plain'}", "{'byKind.mobile.phone': 42}",
                "{'byKind.mobile.phone': {'$eq': 'plain'}}", "{'byKind.mobile.phone': {'$ne': 'plain'}}",
                "{'byKind.mobile.phone': {'$in': [" + BIN + ", 'plain']}}",
                "{'byKind.mobile.phone': {'$nin': ['plain']}}", "{'byKind.mobile.phone': {'$in': 'plain'}}",
                "{'byKind.mobile.phone': {'$gt': " + BIN + "}}", "{'byKind.mobile.phone': {'$regex': 'plain'}}",
                "{'byKind.mobile.phone': {'$not': {'$eq': 'plain'}}}",
                "{'$or': [{'tenant': 't'}, {'byKind.mobile.phone': 'plain'}]}",
                "{'$and': [{'byKind.mobile.phone': 'plain'}]}", "{'$nor': [{'byKind.mobile.phone': 'plain'}]}",
                "{'byKind.mobile': {'phone': 'plain'}}", "{'byKind.mobile': {'$eq': {'phone': 'plain'}}}",
                "{'byKind.mobile': {'$in': [{'kind': 'm', 'phone': 'plain'}]}}",
                "{'byKind.mobile.phone.inner': 'plain'}", "{'byKind': {'mobile': {'phone': 'plain'}}}",
                "{'byKind': {'$in': [{'mobile': {'phone': 'plain'}}]}}", "{'contacts': [{'phone': 'plain'}]}",
                "{'contacts': {'$all': [{'kind': 'm', 'phone': 'plain'}]}}",
                "{'contacts.phone': 'plain'}", "{'contacts': {'$elemMatch': {'phone': 'plain'}}}",
                "{'contacts': {'$all': [{'$elemMatch': {'phone': 'plain'}}]}}",
                "{'contacts': {'$elemMatch': {'$eq': {'phone': 'plain'}}}}",
                "{'contacts': {'$not': {'$elemMatch': {'$in': [{'phone': 'plain'}]}}}}",
                "{'byKind.mobile': {'$elemMatch': {'$eq': {'phone': 'plain'}}}}",
                "{'contacts': {'kind': 'm', '$comment': 'x', 'phone': 'plain'}}",
                "{'byKind': {'mobile.phone': 'plain'}}",
                "{'byKind': {'$eq': {'mobile': {'$elemMatch': {'phone': 'plain'}}}}}")) {
            assertThatThrownBy(() -> members.checkFilter("members", doc(filter))).as(filter)
                    .isInstanceOf(EncryptedFieldNotQueryableException.class)
                    .hasMessageContaining("contact.phone")
                    .hasMessageNotContaining("plain");
        }
        for (String filter : List.of("{'email': 'plain'}", "{'email': {'$in': ['plain']}}",
                "{'email': {'$regex': 'pl'}}", "{'email.inner': 'x'}")) {
            assertThatThrownBy(() -> members.checkFilter("members", doc(filter))).as(filter)
                    .isInstanceOf(EncryptedFieldNotQueryableException.class)
                    .hasMessageContaining("member.email")
                    .hasMessageNotContaining("plain");
        }
        assertThatThrownBy(() -> members.checkFilter("members", doc("{'address': {'zip': 'plain'}}")))
                .isInstanceOf(EncryptedFieldNotQueryableException.class)
                .hasMessageContaining("address.zip")
                .hasMessageNotContaining("plain");
        assertThatThrownBy(() -> members.checkFilter("members", doc("{'byKind.mobile.phone': {'$gt': " + BIN + "}}")))
                .hasMessageContaining("$gt");
        assertThatThrownBy(() -> members.checkFilter("members", new BsonDocument("byKind.mobile.phone",
                new BsonRegularExpression("plain")))).hasMessageContaining("$regex");
    }

    @Test
    void filter_withOpenFleValuesNullAndExistence_passes() {
        var members = membersGuard();
        for (String filter : List.of("{'byKind.mobile.phone': " + BIN + "}", "{'byKind.mobile.phone': null}",
                "{'byKind.mobile.phone': {'$eq': " + BIN + "}}", "{'byKind.mobile.phone': {'$ne': null}}",
                "{'byKind.mobile.phone': {'$in': [" + BIN + ", null]}}", "{'byKind.mobile.phone': {'$nin': []}}",
                "{'byKind.mobile.phone': {'$exists': true}}", "{'byKind.mobile.phone': {'$type': 'binData'}}",
                "{'byKind.mobile.phone': {'$not': {'$in': [" + BIN + "]}}}", "{'byKind.mobile': {'phone': " + BIN + "}}",
                "{'byKind.mobile': {'$exists': true}}", "{'byKind': {'mobile': {'phone': " + BIN + "}}}",
                "{'byKind': {'$exists': true}}", "{'contacts': {'$size': 2}}", "{'contacts': [{'phone': " + BIN + "}]}",
                "{'address': {'zip': null}}", "{'contacts': {'$elemMatch': {'phone': " + BIN + "}}}",
                "{'email': " + BIN + "}", "{'contacts.phone': {'$in': [" + BIN + "]}}",
                "{'_id': 'm1', 'tenant': 'plain'}", "{'contacts': {'$elemMatch': {'kind': 'mobile'}}}",
                "{'contacts': {'$all': [{'$elemMatch': {'phone': {'$exists': true}}}]}}",
                "{'$expr': {'$eq': ['$byKind.mobile.phone', 'plain']}}")) {
            assertThatCode(() -> members.checkFilter("members", doc(filter))).as(filter)
                    .doesNotThrowAnyException();
        }
        assertThatCode(() -> members.checkFilter("elsewhere", doc("{'byKind.mobile.phone': 'plain'}")))
                .doesNotThrowAnyException();
    }

    @Test
    void arrayFilters_areCheckedAtThePathsTheUpdateNamesWithTheirIdentifier() {
        var members = membersGuard();
        BsonDocument update = doc("{'$set': {'contacts.$[c].kind': 'x'}}");

        for (String filter : List.of("{'c.phone': 'plain'}", "{'c': {'phone': 'plain'}}",
                "{'c.phone': {'$in': ['plain']}}", "{'$or': [{'c.kind': 'k'}, {'c.phone': 'plain'}]}")) {
            assertThatThrownBy(() -> members.checkArrayFilters("members", update, List.of(doc(filter)))).as(filter)
                    .isInstanceOf(EncryptedFieldNotQueryableException.class)
                    .hasMessageContaining("contact.phone")
                    .hasMessageNotContaining("plain");
        }
        for (String filter : List.of("{'c.phone': " + BIN + "}", "{'c.kind': 'plain'}", "{'other.phone': 'plain'}",
                "{'c.phone': {'$exists': true}}")) {
            assertThatCode(() -> members.checkArrayFilters("members", update, List.of(doc(filter)))).as(filter)
                    .doesNotThrowAnyException();
        }
    }

    @Test
    void upsertFilter_withInOrAll_isRefused_whenAnElementIsUnencrypted() {
        var members = membersGuard();
        for (String filter : List.of("{'email': {'$in': ['plain']}}", "{'email': {'$all': ['plain']}}",
                "{'email': {'$in': [" + BIN + ", 'plain']}}", "{'address': {'$in': [{'zip': 'plain'}]}}")) {
            assertThatThrownBy(() -> members.checkUpsertFilter("members", doc(filter))).as(filter)
                    .isInstanceOf(UnencryptedWriteException.class)
                    .hasMessageNotContaining("plain");
        }
        assertThatCode(() -> members.checkUpsertFilter("members", doc("{'email': {'$in': [" + BIN + "]}}")))
                .doesNotThrowAnyException();
    }

    private static EncryptedFieldWriteGuard membersGuard() {
        return new EncryptedFieldWriteGuard(
                () -> new EncryptedFieldScanner().scan(EncryptedFieldScannerTest.context(Member.class)));
    }

    @Test
    void aFieldOfAnUnwrappedType_isGuardedUnderItsStoredName() {
        var patients = new EncryptedFieldWriteGuard(
                () -> new EncryptedFieldScanner().scan(EncryptedFieldScannerTest.context(Patient.class)));

        assertThatThrownBy(() -> patients.checkUpdate("patients", doc("{'$set': {'ins_number': 'x'}}")))
                .isInstanceOf(UnencryptedWriteException.class).hasMessageContaining("ins_number");
        assertThatThrownBy(() -> patients.checkDocument("patients", doc("{'_id': 1, 'ins_number': 'x'}")))
                .isInstanceOf(UnencryptedWriteException.class);
        assertThatCode(() -> patients.checkUpdate("patients", doc("{'$set': {'ins_number': " + BIN + "}}")))
                .doesNotThrowAnyException();
    }

    @Test
    void anOpenFleValue_isRecognisedByItsSubtype() {
        assertThatCode(() -> guard.checkDocument("accounts", new BsonDocument("secret",
                new BsonBinary(Envelope.BSON_SUBTYPE, new byte[] {1})))).doesNotThrowAnyException();
    }

    private void update(String json) {
        guard.checkUpdate("accounts", doc(json));
    }

    private void pipeline(String stage) {
        guard.checkPipeline("accounts", List.of(doc(stage)));
    }

    private static BsonDocument doc(String json) {
        return BsonDocument.parse(json.replace('\'', '"'));
    }
}
