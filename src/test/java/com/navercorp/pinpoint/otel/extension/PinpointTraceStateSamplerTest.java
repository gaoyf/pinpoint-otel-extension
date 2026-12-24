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
import io.opentelemetry.api.trace.Span;
import io.opentelemetry.api.trace.SpanContext;
import io.opentelemetry.api.trace.SpanKind;
import io.opentelemetry.api.trace.TraceFlags;
import io.opentelemetry.api.trace.TraceState;
import io.opentelemetry.context.Context;
import io.opentelemetry.sdk.trace.data.LinkData;
import io.opentelemetry.sdk.trace.samplers.Sampler;
import io.opentelemetry.sdk.trace.samplers.SamplingDecision;
import io.opentelemetry.sdk.trace.samplers.SamplingResult;
import org.junit.jupiter.api.Test;

import java.util.Arrays;
import java.util.Collections;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class PinpointTraceStateSamplerTest {

    private static final String TRACE_ID = "0102030405060708090a0b0c0d0e0f10";

    private static final AttributeKey<String> NATIVE_TRANSACTION_ID =
            AttributeKey.stringKey(NativeTraceContext.ATTRIBUTE_TRANSACTION_ID);
    private static final AttributeKey<Long> NATIVE_SPAN_ID =
            AttributeKey.longKey(NativeTraceContext.ATTRIBUTE_SPAN_ID);
    private static final AttributeKey<Long> NATIVE_PARENT_SPAN_ID =
            AttributeKey.longKey(NativeTraceContext.ATTRIBUTE_PARENT_SPAN_ID);

    private static SamplingResult invoke(Sampler sampler) {
        return sampler.shouldSample(
                Context.root(), TRACE_ID, "name",
                SpanKind.CLIENT, Attributes.empty(), Collections.emptyList());
    }

    private static Attributes nativeHttpHeaders() {
        return Attributes.builder()
                .put(AttributeKey.stringArrayKey("http.request.header.pinpoint-traceid"),
                        Collections.singletonList("native-agent^1700000000000^17"))
                .put(AttributeKey.stringArrayKey("http.request.header.pinpoint-spanid"),
                        Collections.singletonList("-9223372036854775807"))
                .put(AttributeKey.stringArrayKey("http.request.header.pinpoint-pspanid"),
                        Collections.singletonList("9223372036854775806"))
                .build();
    }

    @Test
    void shouldSample_injectsPpEntry_andPreservesDecisionAndAttributes() {
        Sampler sampler = new PinpointTraceStateSampler(
                Sampler.alwaysOn(), "my-svc", "my-app", 1010);

        SamplingResult result = invoke(sampler);

        assertThat(result.getDecision()).isEqualTo(SamplingDecision.RECORD_AND_SAMPLE);
        TraceState updated = result.getUpdatedTraceState(TraceState.getDefault());
        assertThat(updated.get("pp")).isEqualTo("svc:my-svc;app:my-app;type:1010");
    }

    @Test
    void shouldSample_preservesDropDecision_butStillUpdatesTraceState() {
        // Rationale: a dropped local decision still propagates downstream; the next hop
        // may re-sample, and the Pinpoint context must survive across that boundary.
        Sampler sampler = new PinpointTraceStateSampler(
                Sampler.alwaysOff(), "my-svc", "my-app", null);

        SamplingResult result = invoke(sampler);

        assertThat(result.getDecision()).isEqualTo(SamplingDecision.DROP);
        TraceState updated = result.getUpdatedTraceState(TraceState.getDefault());
        assertThat(updated.get("pp")).isEqualTo("svc:my-svc;app:my-app");
    }

    @Test
    void shouldSample_preservesExistingOtherVendorEntries() {
        TraceState parentTs = TraceState.builder()
                .put("dd", "s:1")
                .put("nr", "opaque")
                .build();
        Sampler sampler = new PinpointTraceStateSampler(
                Sampler.alwaysOn(), "my-svc", "my-app", 1010);

        TraceState updated = sampler
                .shouldSample(Context.root(), TRACE_ID, "name", SpanKind.CLIENT,
                        Attributes.empty(), Collections.emptyList())
                .getUpdatedTraceState(parentTs);

        assertThat(updated.get("pp")).isEqualTo("svc:my-svc;app:my-app;type:1010");
    }

    @Test
    void shouldSample_preservesDelegateTraceStateUpdates() {
        Sampler otWritingDelegate = new Sampler() {
            @Override
            public SamplingResult shouldSample(Context parentContext, String traceId, String name,
                                               SpanKind spanKind, Attributes attributes,
                                               List<LinkData> parentLinks) {
                return new SamplingResult() {
                    @Override
                    public SamplingDecision getDecision() {
                        return SamplingDecision.RECORD_AND_SAMPLE;
                    }

                    @Override
                    public Attributes getAttributes() {
                        return Attributes.empty();
                    }

                    @Override
                    public TraceState getUpdatedTraceState(TraceState parentTraceState) {
                        return parentTraceState.toBuilder().put("ot", "th:8").build();
                    }
                };
            }

            @Override
            public String getDescription() {
                return "OtWritingSampler";
            }
        };
        Sampler sampler = new PinpointTraceStateSampler(otWritingDelegate, "my-svc", "my-app", null);

        TraceState updated = invoke(sampler).getUpdatedTraceState(TraceState.getDefault());

        assertThat(updated.get("ot")).isEqualTo("th:8");
        assertThat(updated.get("pp")).isEqualTo("svc:my-svc;app:my-app");
    }

    @Test
    void shouldSample_typeOmittedFromValueWhenNull() {
        Sampler sampler = new PinpointTraceStateSampler(
                Sampler.alwaysOn(), "my-svc", "my-app", null);

        SamplingResult result = invoke(sampler);

        assertThat(result.getUpdatedTraceState(TraceState.getDefault()).get("pp"))
                .isEqualTo("svc:my-svc;app:my-app");
    }

    @Test
    void constructor_requiresSvcOrApp() {
        assertThatThrownBy(() -> new PinpointTraceStateSampler(Sampler.alwaysOn(), null, null, 1010))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> new PinpointTraceStateSampler(Sampler.alwaysOn(), "", "", 1010))
                .isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void constructor_requiresDelegate() {
        assertThatThrownBy(() -> new PinpointTraceStateSampler(null, "svc", "app", null))
                .isInstanceOf(NullPointerException.class);
    }

    @Test
    void getDescription_includesDelegateAndPpValue() {
        Sampler sampler = new PinpointTraceStateSampler(
                Sampler.alwaysOn(), "my-svc", "my-app", 1010);

        assertThat(sampler.getDescription())
                .contains("PinpointTraceStateSampler")
                .contains(Sampler.alwaysOn().getDescription())
                .contains("svc:my-svc;app:my-app;type:1010");
    }

    private static final String CALLER_PP = "svc:caller-team;app:caller-api;type:1010";

    private static Context remoteParent(TraceState traceState) {
        SpanContext remote = SpanContext.createFromRemoteParent(
                TRACE_ID, "00f067aa0ba902b7", TraceFlags.getSampled(), traceState);
        return Context.root().with(Span.wrap(remote));
    }

    private static Context localParent(TraceState traceState) {
        SpanContext local = SpanContext.create(
                TRACE_ID, "00f067aa0ba902b8", TraceFlags.getSampled(), traceState);
        return Context.root().with(Span.wrap(local));
    }

    private static TraceState traceStateOf(SamplingResult result, Context parentContext) {
        return result.getUpdatedTraceState(Span.fromContext(parentContext).getSpanContext().getTraceState());
    }

    @Test
    void remoteServerSpan_keepsTheCallersPpEntry() {
        Sampler sampler = new PinpointTraceStateSampler(Sampler.alwaysOn(), "my-svc", "my-app", 1220);
        Context parent = remoteParent(TraceState.builder().put("pp", CALLER_PP).put("dd", "s:1").build());

        SamplingResult result = sampler.shouldSample(parent, TRACE_ID, "GET /order", SpanKind.SERVER,
                Attributes.empty(), Collections.emptyList());

        assertThat(traceStateOf(result, parent).get("pp")).isEqualTo(CALLER_PP);
        assertThat(traceStateOf(result, parent).get("dd")).isEqualTo("s:1");
        assertThat(result.getDecision()).isEqualTo(SamplingDecision.RECORD_AND_SAMPLE);
    }

    @Test
    void remoteServerSpan_withNativeHeadersAddsLinkAttributesWithoutChangingTraceState() {
        Sampler sampler = new PinpointTraceStateSampler(Sampler.alwaysOn(), "my-svc", "my-app", 1220);
        Context parent = remoteParent(TraceState.builder().put("pp", CALLER_PP).put("dd", "s:1").build());

        SamplingResult result = sampler.shouldSample(parent, TRACE_ID, "GET /order", SpanKind.SERVER,
                nativeHttpHeaders(), Collections.emptyList());

        assertThat(result.getDecision()).isEqualTo(SamplingDecision.RECORD_AND_SAMPLE);
        assertThat(result.getAttributes().get(NATIVE_TRANSACTION_ID))
                .isEqualTo("native-agent^1700000000000^17");
        assertThat(result.getAttributes().get(NATIVE_SPAN_ID)).isEqualTo(-9223372036854775807L);
        assertThat(result.getAttributes().get(NATIVE_PARENT_SPAN_ID)).isEqualTo(9223372036854775806L);
        assertThat(traceStateOf(result, parent).get("pp")).isEqualTo(CALLER_PP);
        assertThat(traceStateOf(result, parent).get("dd")).isEqualTo("s:1");
    }

    @Test
    void serverSpan_withoutNativeHeadersDoesNotAddNativeAttributes() {
        Sampler sampler = new PinpointTraceStateSampler(Sampler.alwaysOn(), "my-svc", "my-app", 1220);
        Context parent = remoteParent(TraceState.getDefault());

        SamplingResult result = sampler.shouldSample(parent, TRACE_ID, "GET /order", SpanKind.SERVER,
                Attributes.empty(), Collections.emptyList());

        assertThat(result.getAttributes().get(NATIVE_TRANSACTION_ID)).isNull();
        assertThat(result.getAttributes().get(NATIVE_SPAN_ID)).isNull();
        assertThat(result.getAttributes().get(NATIVE_PARENT_SPAN_ID)).isNull();
    }

    @Test
    void consumerSpan_doesNotInterpretHttpHeadersAsNativeContext() {
        Sampler sampler = new PinpointTraceStateSampler(Sampler.alwaysOn(), "my-svc", "my-app", 1220);
        Context parent = remoteParent(TraceState.getDefault());

        SamplingResult result = sampler.shouldSample(parent, TRACE_ID, "orders process", SpanKind.CONSUMER,
                nativeHttpHeaders(), Collections.emptyList());

        assertThat(result.getAttributes().get(NATIVE_TRANSACTION_ID)).isNull();
    }

    @Test
    void remoteConsumerSpan_keepsTheCallersPpEntry() {
        Sampler sampler = new PinpointTraceStateSampler(Sampler.alwaysOn(), "my-svc", "my-app", 1220);
        Context parent = remoteParent(TraceState.builder().put("pp", CALLER_PP).build());

        SamplingResult result = sampler.shouldSample(parent, TRACE_ID, "orders process", SpanKind.CONSUMER,
                Attributes.empty(), Collections.emptyList());

        assertThat(traceStateOf(result, parent).get("pp")).isEqualTo(CALLER_PP);
    }

    @Test
    void localClientSpan_replacesTheCallersPpWithOurOwn() {
        Sampler sampler = new PinpointTraceStateSampler(Sampler.alwaysOn(), "my-svc", "my-app", 1220);
        Context parent = localParent(TraceState.builder().put("pp", CALLER_PP).put("dd", "s:1").build());

        SamplingResult result = sampler.shouldSample(parent, TRACE_ID, "GET", SpanKind.CLIENT,
                Attributes.empty(), Collections.emptyList());

        assertThat(traceStateOf(result, parent).get("pp")).isEqualTo("svc:my-svc;app:my-app;type:1220");
        assertThat(traceStateOf(result, parent).get("dd")).isEqualTo("s:1");
    }

    @Test
    void localServerSpan_getsNoPpEither() {
        Sampler sampler = new PinpointTraceStateSampler(Sampler.alwaysOn(), "my-svc", "my-app", 1220);
        Context parent = localParent(TraceState.getDefault());

        SamplingResult result = sampler.shouldSample(parent, TRACE_ID, "GET /ping", SpanKind.SERVER,
                Attributes.empty(), Collections.emptyList());

        assertThat(traceStateOf(result, parent).get("pp")).isNull();
    }

    @Test
    void rootServerSpan_getsNoPp_butItsClientChildDoes() {
        Sampler sampler = new PinpointTraceStateSampler(Sampler.alwaysOn(), "my-svc", "my-app", 1220);

        SamplingResult server = sampler.shouldSample(Context.root(), TRACE_ID, "GET /", SpanKind.SERVER,
                Attributes.empty(), Collections.emptyList());
        assertThat(server.getUpdatedTraceState(TraceState.getDefault()).get("pp")).isNull();

        Context serverCtx = localParent(server.getUpdatedTraceState(TraceState.getDefault()));
        SamplingResult client = sampler.shouldSample(serverCtx, TRACE_ID, "GET", SpanKind.CLIENT,
                Attributes.empty(), Collections.emptyList());
        assertThat(traceStateOf(client, serverCtx).get("pp")).isEqualTo("svc:my-svc;app:my-app;type:1220");
    }

    @Test
    void kafkaReceiveThenProcess_neitherConsumerSpanCarriesOurPp() {
        Sampler sampler = new PinpointTraceStateSampler(Sampler.alwaysOn(), "my-svc", "my-app", 1220);

        SamplingResult receive = sampler.shouldSample(Context.root(), TRACE_ID, "orders receive", SpanKind.CONSUMER,
                Attributes.empty(), Collections.emptyList());
        TraceState receiveTs = receive.getUpdatedTraceState(TraceState.getDefault());
        assertThat(receiveTs.get("pp")).isNull();

        Context receiveCtx = localParent(receiveTs);
        SamplingResult process = sampler.shouldSample(receiveCtx, TRACE_ID, "orders process", SpanKind.CONSUMER,
                Attributes.empty(), Collections.emptyList());
        assertThat(traceStateOf(process, receiveCtx).get("pp")).isNull();

        Context processCtx = localParent(traceStateOf(process, receiveCtx));
        SamplingResult producer = sampler.shouldSample(processCtx, TRACE_ID, "orders-out publish", SpanKind.PRODUCER,
                Attributes.empty(), Collections.emptyList());
        assertThat(traceStateOf(producer, processCtx).get("pp")).isEqualTo("svc:my-svc;app:my-app;type:1220");
    }

    @Test
    void rootProducerAndClientSpans_getOurPp() {
        Sampler sampler = new PinpointTraceStateSampler(Sampler.alwaysOn(), "my-svc", "my-app", 1220);

        for (SpanKind kind : new SpanKind[]{SpanKind.CLIENT, SpanKind.PRODUCER, SpanKind.INTERNAL}) {
            SamplingResult result = sampler.shouldSample(Context.root(), TRACE_ID, "root", kind,
                    Attributes.empty(), Collections.emptyList());
            assertThat(result.getUpdatedTraceState(TraceState.getDefault()).get("pp"))
                    .as("kind %s", kind)
                    .isEqualTo("svc:my-svc;app:my-app;type:1220");
        }
    }

    @Test
    void isEntrySpan_matrix() {
        assertThat(PinpointTraceStateSampler.isEntrySpan(SpanKind.SERVER)).isTrue();
        assertThat(PinpointTraceStateSampler.isEntrySpan(SpanKind.CONSUMER)).isTrue();
        assertThat(PinpointTraceStateSampler.isEntrySpan(SpanKind.CLIENT)).isFalse();
        assertThat(PinpointTraceStateSampler.isEntrySpan(SpanKind.PRODUCER)).isFalse();
        assertThat(PinpointTraceStateSampler.isEntrySpan(SpanKind.INTERNAL)).isFalse();
    }
}
