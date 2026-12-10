import test from "node:test";
import assert from "node:assert/strict";
import { encodeTrackV4Batch, decodeTrackV4Batch, decodeTrackV4BatchResponse, decodeTrackMetadata } from "../shared/extended-metadata.mjs";

const uri=n=>`spotify:track:${String(n).padStart(22,"0")}`;
const vi=n=>{const a=[];do{let b=n%128;n=Math.floor(n/128);a.push(n?b|128:b);}while(n);return a;};
const f=(n,b)=>[...vi(n*8+2),...vi(b.length),...b];
const s=(n,v)=>f(n,Buffer.from(v));
const v=(n,x)=>[...vi(n*8),...vi(x)];
const any=(p,type="type.googleapis.com/spotify.metadata.Track")=>[...s(1,type),...f(2,p)];
const entity=(u,p,status=200)=>f(3,[...f(1,v(1,status)),...s(2,u),...f(3,any(p))]);
const response=(entries)=>f(2,[...f(1,v(1,0)),...v(2,10),...entries.flat()]);

test("encodes repeated TRACK_V4 requests with canonical URI mapping",()=>{
  assert.ok(encodeTrackV4Batch([uri(1),uri(2)]) instanceof Uint8Array);
});
test("rejects empty, oversized, duplicate, and malformed batches",()=>{
  assert.throws(()=>encodeTrackV4Batch([]));
  assert.throws(()=>encodeTrackV4Batch(Array.from({length:51},(_,i)=>uri(i+1))));
  assert.throws(()=>encodeTrackV4Batch([uri(1),uri(1)]));
  assert.throws(()=>encodeTrackV4Batch(["bad"]));
});
test("decodes payloads by URI regardless of response ordering",()=>{
  const a=Uint8Array.from([1,2]), b=Uint8Array.from([3,4]);
  const result=decodeTrackV4Batch(Uint8Array.from(response([entity(uri(2),b),entity(uri(1),a)])),[uri(1),uri(2)]);
  assert.deepEqual([...result.keys()],[uri(2),uri(1)]);
  assert.deepEqual([...result.get(uri(1)).payload],[1,2]);
  assert.equal(result.get(uri(1)).typeUrl,"type.googleapis.com/spotify.metadata.Track");
  assert.equal(result.get(uri(1)).statusCode,200);
});
test("decodes the Any wrapper and ignores unrequested entities",()=>{
  const payload=Uint8Array.from([8,3,18,1,65]);
  const result=decodeTrackV4Batch(Uint8Array.from(response([entity(uri(1),payload),entity(uri(2),payload,404)])),[uri(1)]);
  assert.equal(result.size,1);
  assert.deepEqual([...result.get(uri(1)).payload],[...payload]);
});
test("isolates malformed per-entry Any payloads and rejects invalid requested URIs",()=>{
  const validTrack = Uint8Array.from([...s(2, "Peer Track"), ...v(7, 240000)]);
  const bytes = Uint8Array.from(response([
    f(3, [...f(1, v(1, 200)), ...s(2, uri(1)), ...f(3, [0x0a, 0x80])]),
    entity(uri(2), validTrack, 200),
  ]));
  const decoded = decodeTrackV4BatchResponse(bytes, [uri(1), uri(2)]);
  assert.equal(decoded.fatalStatus, 0);
  assert.equal(decoded.entries.get(uri(1)).malformed, true);
  assert.equal(decoded.entries.get(uri(1)).payload, null);
  assert.equal(decoded.entries.get(uri(2)).statusCode, 200);
  assert.equal(decodeTrackMetadata(decoded.entries.get(uri(2))).durationMs, 120000);
  assert.throws(()=>decodeTrackV4Batch(new Uint8Array(),["bad"]),/Invalid requested/);
});
test("rejects truncated and oversized responses",()=>{
  assert.throws(()=>decodeTrackV4Batch(Uint8Array.from([0x12,0x08,0x10]),[uri(1)]),/Truncated/);
  assert.throws(()=>decodeTrackV4Batch(new Uint8Array(4*1024*1024+1),[uri(1)]),/too large/);
});

test("decodes the observed Spotify metadata Track payload into library fields",()=>{
  const title="Example song", artist="Example artist", album="Example album", durationMs=180000;
  const track=Uint8Array.from([
    ...s(2,title),
    ...f(3,s(2,album)),
    ...f(4,s(2,artist)),
    ...v(7,durationMs*2),
  ]);
  const entries=decodeTrackV4Batch(Uint8Array.from(response([entity(uri(1),track)])),[uri(1)]);
  assert.deepEqual(decodeTrackMetadata(entries.get(uri(1))),{
    title,artist,artists:[{name:artist}],album,durationMs,
  });
});

test("leaves unknown Any types unparsed and rejects malformed Track fields",()=>{
  assert.equal(decodeTrackMetadata({
    typeUrl:"type.googleapis.com/unknown.Track",payload:Uint8Array.from(s(2,"Not trusted")),
  }),null);
  assert.throws(()=>decodeTrackMetadata({
    typeUrl:"type.googleapis.com/spotify.metadata.Track",payload:Uint8Array.from([0x12,0x08,0x41]),
  }),/Truncated/);
});

test("decodeTrackV4BatchResponse surfaces provider 401/403/429 statuses even with empty entries",()=>{
  for (const code of [401, 403, 429]) {
    const emptyKindArray = Uint8Array.from(f(2, [...f(1, v(1, code)), ...v(2, 10)]));
    const decoded = decodeTrackV4BatchResponse(emptyKindArray, [uri(1)]);
    assert.equal(decoded.providerStatus, code);
    assert.equal(decoded.fatalStatus, code);
    assert.equal(decoded.entries.size, 0);
    assert.equal(decodeTrackV4Batch(emptyKindArray, [uri(1)]).size, 0);

    const omittedKindArray = Uint8Array.from(f(2, [...f(1, v(1, code))]));
    const decodedOmitted = decodeTrackV4BatchResponse(omittedKindArray, [uri(1)]);
    assert.equal(decodedOmitted.providerStatus, code);
    assert.equal(decodedOmitted.fatalStatus, code);
  }
});

test("decodeTrackV4BatchResponse normalizes absent or out-of-range status codes to 0",()=>{
  const bytes = Uint8Array.from(f(2, [
    ...f(1, v(1, 99999)),
    ...v(2, 10),
    ...f(3, [...s(2, uri(1)), ...f(3, any(Uint8Array.from([1, 2])))]),
  ]));
  const decoded = decodeTrackV4BatchResponse(bytes, [uri(1)]);
  assert.equal(decoded.providerStatus, 0);
  assert.equal(decoded.fatalStatus, 0);
  assert.equal(decoded.entries.get(uri(1)).statusCode, 0);
  assert.equal(decoded.entries.get(uri(1)).providerStatus, 0);
});

test("decodeTrackV4BatchResponse retains fatal status and complete metadata across all duplicate permutations",()=>{
  const completeTrack = Uint8Array.from([...s(2, "Track Title"), ...v(7, 360000)]);
  const partialTrack = Uint8Array.from([...s(2, "Partial Title Only")]);
  for (const code of [401, 403, 429]) {
    const completeThenFatal = Uint8Array.from(f(2, [
      ...v(2, 10),
      ...entity(uri(1), completeTrack, 200),
      ...f(3, [...f(1, v(1, code)), ...s(2, uri(1))]),
    ]));
    const fatalThenComplete = Uint8Array.from(f(2, [
      ...v(2, 10),
      ...f(3, [...f(1, v(1, code)), ...s(2, uri(1))]),
      ...entity(uri(1), completeTrack, 200),
    ]));
    const completeThenPartialThenFatal = Uint8Array.from(f(2, [
      ...v(2, 10),
      ...entity(uri(1), completeTrack, 200),
      ...entity(uri(1), partialTrack, 200),
      ...f(3, [...f(1, v(1, code)), ...s(2, uri(1))]),
    ]));
    const partialThenCompleteThenFatal = Uint8Array.from(f(2, [
      ...v(2, 10),
      ...entity(uri(1), partialTrack, 200),
      ...entity(uri(1), completeTrack, 200),
      ...f(3, [...f(1, v(1, code)), ...s(2, uri(1))]),
    ]));
    for (const bytes of [completeThenFatal, fatalThenComplete, completeThenPartialThenFatal, partialThenCompleteThenFatal]) {
      const decoded = decodeTrackV4BatchResponse(bytes, [uri(1)]);
      assert.equal(decoded.fatalStatus, code);
      assert.equal(decoded.entries.get(uri(1)).statusCode, 200);
      assert.equal(decoded.entries.get(uri(1)).fatalStatus, code);
      assert.equal(decodeTrackMetadata(decoded.entries.get(uri(1))).title, "Track Title");
      assert.equal(decodeTrackMetadata(decoded.entries.get(uri(1))).durationMs, 180000);
    }
  }
  const partialThenComplete = Uint8Array.from(f(2, [
    ...v(2, 10),
    ...entity(uri(1), partialTrack, 200),
    ...entity(uri(1), completeTrack, 200),
  ]));
  const decoded = decodeTrackV4BatchResponse(partialThenComplete, [uri(1)]);
  assert.equal(decoded.fatalStatus, 0);
  assert.equal(decoded.entries.get(uri(1)).statusCode, 200);
  assert.equal(decodeTrackMetadata(decoded.entries.get(uri(1))).title, "Track Title");
  assert.equal(decodeTrackMetadata(decoded.entries.get(uri(1))).durationMs, 180000);
});

test("decodeTrackV4BatchResponse isolates malformed fatal Any entries without losing valid peers",()=>{
  const validTrack = Uint8Array.from([...s(2, "Peer Track"), ...v(7, 360000)]);
  for (const code of [401, 403, 429]) {
    const malformedFirst = Uint8Array.from(f(2, [
      ...v(2, 10),
      ...f(3, [...f(1, v(1, code)), ...s(2, uri(1)), ...f(3, [0x0a, 0x80])]),
      ...entity(uri(2), validTrack, 200),
    ]));
    const validFirst = Uint8Array.from(f(2, [
      ...v(2, 10),
      ...entity(uri(2), validTrack, 200),
      ...f(3, [...f(1, v(1, code)), ...s(2, uri(1)), ...f(3, [0x0a, 0x80])]),
    ]));
    for (const bytes of [malformedFirst, validFirst]) {
      const decoded = decodeTrackV4BatchResponse(bytes, [uri(1), uri(2)]);
      assert.equal(decoded.fatalStatus, code);
      assert.equal(decoded.entries.get(uri(1)).statusCode, code);
      assert.equal(decoded.entries.get(uri(1)).fatalStatus, code);
      assert.equal(decoded.entries.get(uri(1)).malformed, true);
      assert.equal(decoded.entries.get(uri(2)).statusCode, 200);
      assert.equal(decodeTrackMetadata(decoded.entries.get(uri(2))).durationMs, 180000);
    }
  }
});
