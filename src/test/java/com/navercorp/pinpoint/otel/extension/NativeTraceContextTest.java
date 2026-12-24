/*
 * Copyright 2026 NAVER Corp.
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 * http://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 */

package com.navercorp.pinpoint.otel.extension;

import io.opentelemetry.api.common.AttributeKey;
import io.opentelemetry.api.common.Attributes;
import org.junit.jupiter.api.Test;

import java.util.Arrays;
import java.util.Collections;

import static org.assertj.core.api.Assertions.assertThat;

class NativeTraceContextTest {

    private static Attributes headers(String transactionId, String spanId, String parentSpanId) {
        return Attributes.builder()
                .put(AttributeKey.stringArrayKey("http.request.header.pinpoint-traceid"),
                        Collections.singletonList(transactionId))
                .put(AttributeKey.stringArrayKey("http.request.header.pinpoint-spanid"),
                        Collections.singletonList(spanId))
                .put(AttributeKey.stringArrayKey("http.request.header.pinpoint-pspanid"),
                        Collections.singletonList(parentSpanId))
                .build();
    }

    @Test
    void parsesNativeHttpRequestHeaders() {
        NativeTraceContext context = NativeTraceContext.fromHttpRequestAttributes(
                headers("agent^1700000000000^17", "-9223372036854775807", "9223372036854775806"));

        assertThat(context).isNotNull();
        assertThat(context.getTransactionId()).isEqualTo("agent^1700000000000^17");
        assertThat(context.getSpanId()).isEqualTo(-9223372036854775807L);
        assertThat(context.getParentSpanId()).isEqualTo(9223372036854775806L);
    }

    @Test
    void acceptsNegativeSpanIdsBecausePinpointUsesSignedLongs() {
        NativeTraceContext context = NativeTraceContext.fromHttpRequestAttributes(
                headers("agent^1700000000000^17", "-2", "-3"));

        assertThat(context).isNotNull();
        assertThat(context.getSpanId()).isEqualTo(-2L);
        assertThat(context.getParentSpanId()).isEqualTo(-3L);
    }

    @Test
    void rejectsNullSpanIdSentinel() {
        assertThat(NativeTraceContext.fromHttpRequestAttributes(
                headers("agent^1700000000000^17", "-1", "2"))).isNull();
        assertThat(NativeTraceContext.fromHttpRequestAttributes(
                headers("agent^1700000000000^17", "2", "-1"))).isNull();
    }

    @Test
    void rejectsMissingOrMalformedHeaderValues() {
        assertThat(NativeTraceContext.fromHttpRequestAttributes(Attributes.empty())).isNull();
        assertThat(NativeTraceContext.fromHttpRequestAttributes(
                headers("agent^1700000000000^17", "not-a-number", "2"))).isNull();
        assertThat(NativeTraceContext.fromHttpRequestAttributes(
                headers("agent^1700000000000^17", "2", " "))).isNull();
        Attributes duplicateSpanId = Attributes.builder()
                .put(AttributeKey.stringArrayKey("http.request.header.pinpoint-traceid"),
                        Collections.singletonList("agent^1700000000000^17"))
                .put(AttributeKey.stringArrayKey("http.request.header.pinpoint-spanid"),
                        Arrays.asList("2", "3"))
                .put(AttributeKey.stringArrayKey("http.request.header.pinpoint-pspanid"),
                        Collections.singletonList("3"))
                .build();
        assertThat(NativeTraceContext.fromHttpRequestAttributes(duplicateSpanId)).isNull();
    }

    @Test
    void rejectsCombinedOrPaddedTransactionId() {
        assertThat(NativeTraceContext.fromHttpRequestAttributes(
                headers("agent^1700000000000^17,other", "2", "3"))).isNull();
        assertThat(NativeTraceContext.fromHttpRequestAttributes(
                headers(" agent^1700000000000^17", "2", "3"))).isNull();
    }
}
