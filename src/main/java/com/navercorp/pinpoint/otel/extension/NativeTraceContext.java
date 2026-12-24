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

import java.util.List;

/**
 * Pinpoint native context carried by the HTTP request headers written by
 * {@code DefaultRequestTraceWriter}.
 *
 * <p>The HTTP server instrumentation captures the headers as
 * {@code http.request.header.*} attributes before invoking the SDK sampler.
 * This class validates that tuple and translates it to stable, collector-facing
 * span attributes. It deliberately does not reinterpret the native identifiers:
 * the collector remains responsible for validating the transaction id.</p>
 */
final class NativeTraceContext {

    private static final AttributeKey<List<String>> TRACE_ID_HEADER =
            AttributeKey.stringArrayKey("http.request.header.pinpoint-traceid");
    private static final AttributeKey<List<String>> SPAN_ID_HEADER =
            AttributeKey.stringArrayKey("http.request.header.pinpoint-spanid");
    private static final AttributeKey<List<String>> PARENT_SPAN_ID_HEADER =
            AttributeKey.stringArrayKey("http.request.header.pinpoint-pspanid");

    static final String ATTRIBUTE_TRANSACTION_ID = "pinpoint.native.transactionId";
    static final String ATTRIBUTE_SPAN_ID = "pinpoint.native.spanId";
    static final String ATTRIBUTE_PARENT_SPAN_ID = "pinpoint.native.parentSpanId";

    private static final int MAX_TRANSACTION_ID_LENGTH = 512;
    private static final long NULL_SPAN_ID = -1L;

    private final String transactionId;
    private final long spanId;
    private final long parentSpanId;

    private NativeTraceContext(String transactionId, long spanId, long parentSpanId) {
        this.transactionId = transactionId;
        this.spanId = spanId;
        this.parentSpanId = parentSpanId;
    }

    static NativeTraceContext fromHttpRequestAttributes(Attributes attributes) {
        if (attributes == null) {
            return null;
        }

        String transactionId = singleHeaderValue(attributes.get(TRACE_ID_HEADER));
        String spanIdValue = singleHeaderValue(attributes.get(SPAN_ID_HEADER));
        String parentSpanIdValue = singleHeaderValue(attributes.get(PARENT_SPAN_ID_HEADER));
        if (!isValidTransactionId(transactionId) || spanIdValue == null || parentSpanIdValue == null) {
            return null;
        }

        try {
            long spanId = Long.parseLong(spanIdValue);
            long parentSpanId = Long.parseLong(parentSpanIdValue);
            // -1 is Pinpoint's SpanId.NULL sentinel, not a valid client-call span id.
            if (spanId == NULL_SPAN_ID || parentSpanId == NULL_SPAN_ID) {
                return null;
            }
            return new NativeTraceContext(transactionId, spanId, parentSpanId);
        } catch (NumberFormatException e) {
            return null;
        }
    }

    private static String singleHeaderValue(List<String> values) {
        if (values == null || values.size() != 1) {
            return null;
        }
        String value = values.get(0);
        if (value == null || value.isEmpty() || value.length() > MAX_TRANSACTION_ID_LENGTH) {
            return null;
        }
        // Identifiers are single opaque header values. Reject combined, padded or control
        // character values instead of guessing which value the caller intended.
        if (!value.equals(value.trim()) || value.indexOf(',') >= 0) {
            return null;
        }
        for (int i = 0; i < value.length(); i++) {
            if (Character.isISOControl(value.charAt(i))) {
                return null;
            }
        }
        return value;
    }

    private static boolean isValidTransactionId(String transactionId) {
        return transactionId != null
                && !transactionId.isEmpty()
                && transactionId.length() <= MAX_TRANSACTION_ID_LENGTH;
    }

    Attributes toSpanAttributes() {
        return Attributes.builder()
                .put(ATTRIBUTE_TRANSACTION_ID, transactionId)
                .put(ATTRIBUTE_SPAN_ID, spanId)
                .put(ATTRIBUTE_PARENT_SPAN_ID, parentSpanId)
                .build();
    }

    String getTransactionId() {
        return transactionId;
    }

    long getSpanId() {
        return spanId;
    }

    long getParentSpanId() {
        return parentSpanId;
    }
}
