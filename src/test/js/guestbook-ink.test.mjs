// node --test src/test/js/guestbook-ink.test.mjs
import { test } from "node:test";
import assert from "node:assert/strict";
import { createPen } from "../../main/resources/static/leaflet/assets/guestbook/ink.js";

// 펜과 터치 이벤트의 순서를 바꿔 가며 그리기 명령과 마지막 좌표를 검사한다.
async function setup() {
  const marks = [], curves = [], widths = [];
  const context = {
    beginPath() {}, fill() {}, moveTo() {}, clearRect() {}, drawImage() {},
    arc: (x, y) => marks.push([x, y]),
    quadraticCurveTo: (cx, cy, x, y) => curves.push([cx, cy, x, y]),
    stroke() { widths.push(this.lineWidth); },
    getImageData: () => ({ data: new Uint8ClampedArray(100 * 100 * 4).fill(255, 4) })
  };
  let reads = 0;
  const canvas = Object.assign(new EventTarget(), {
    width: 100, height: 100, getContext: () => context, setPointerCapture() {},
    getBoundingClientRect() { reads++; return { left: 0, top: 0, width: 50, height: 50 }; },
    toBlob: callback => callback(new Blob())
  });
  globalThis.window = new EventTarget();
  globalThis.Image = class { async decode() {} };
  globalThis.document = { createElement: () => canvas };
  const pen = createPen(canvas);
  await pen.prepare();

  function emit(type, fields) {
    const event = Object.assign(new Event(type, { cancelable: true }), fields);
    canvas.dispatchEvent(event);
    return event.defaultPrevented;
  }
  const pointer = (type, x, extra) => emit("pointer" + type, {
    pointerId: 1, pointerType: "pen", button: 0, clientX: x, clientY: 10, pressure: .5, ...extra
  });
  const touch = (type, x, touchType = "stylus") => emit("touch" + type, {
    changedTouches: [{ touchType, identifier: touchType === "stylus" ? 0 : 1, clientX: x, clientY: 10 }]
  });
  return { pen, canvas, pointer, touch, marks, curves, widths, reads: () => reads };
}

test("이동 이벤트가 없는 짧은 획도 끝까지 그리며 연속된 획은 분리한다", async () => {
  const { pointer, marks, curves } = await setup();
  for (let i = 0; i < 20; i++) {
    pointer("down", i * 2);
    pointer("up", i * 2 + 1, { pressure: 0 });
    assert.deepEqual(curves[i], [i * 4, 20, i * 4 + 2, 20]);
  }
  assert.equal(marks.length, 20);
});

test("한 번에 받은 모든 좌표를 한 경로로 그리며 필압을 완화한다", async () => {
  const { pointer, curves, widths, reads } = await setup();
  pointer("down", 1);
  pointer("move", 4, { getCoalescedEvents: () => [2, 3, 4].map(clientX => ({ clientX, clientY: 10, pressure: 1 })) });
  assert.deepEqual(curves.map(c => c[2]), [3, 5, 7]);
  assert.equal(widths.length, 1);
  assert.ok(widths[0] > 8 && widths[0] < 13.2);
  pointer("up", 5, { pressure: 0 });
  assert.equal(widths[1], widths[0]);
  assert.equal(reads(), 1);
});

test("스타일러스 터치만 도착해도 그리며 손바닥과 손가락은 무시한다", async () => {
  const { touch, pointer, marks, curves } = await setup();
  pointer("down", 2, { pointerType: "touch" });
  touch("start", 2, "direct");
  assert.ok(touch("start", 3));
  assert.ok(touch("move", 4));
  touch("end", 12, "direct");
  touch("end", 5);
  assert.deepEqual(marks, [[6, 20]]);
  assert.deepEqual(curves.at(-1).slice(2), [10, 20]);
});

for (const first of ["pointer", "touch"]) {
  test(first + "가 먼저 도착해도 같은 펜의 두 입력 경로를 중복 처리하지 않는다", async () => {
    const { touch, pointer, marks, curves } = await setup();
    if (first === "pointer") pointer("down", 2);
    touch("start", 2);
    if (first === "touch") pointer("down", 2);
    touch("move", 3);
    pointer("move", 3);
    pointer("up", 4);
    touch("end", 4);
    assert.equal(marks.length, 1);
    assert.equal(curves.length, 2);
    assert.deepEqual(curves.at(-1).slice(2), [8, 20]);
  });
}

test("취소 좌표로 선을 긋지 않으며 종료 누락 뒤 새 획을 받을 수 있다", async () => {
  const { pointer, touch, marks, curves } = await setup();
  pointer("down", 2);
  pointer("move", 5);
  pointer("cancel", 40);
  assert.deepEqual(curves.at(-1).slice(2), [10, 20]);
  touch("start", 8);
  touch("cancel", 41);
  assert.deepEqual(curves.at(-1).slice(2), [16, 20]);
  pointer("down", 12);
  pointer("down", 22, { pointerId: 2 });
  pointer("up", 23, { pointerId: 2 });
  assert.deepEqual(marks.map(p => p[0]), [4, 16, 24, 44]);
  assert.deepEqual(curves.at(-1), [44, 20, 46, 20]);
});

test("필기 중 화면 크기가 바뀌면 배율을 다시 계산하고 캡처 해제 좌표는 무시한다", async () => {
  const { pointer, canvas, curves } = await setup();
  pointer("down", 1);
  canvas.getBoundingClientRect = () => ({ left: 10, top: 0, width: 100, height: 100 });
  window.dispatchEvent(new Event("resize"));
  pointer("move", 20);
  canvas.dispatchEvent(Object.assign(new Event("lostpointercapture"), { pointerId: 1 }));
  pointer("up", 40);
  assert.deepEqual(curves.at(-1).slice(2), [10, 10]);
  assert.equal(curves.length, 2);
});

test("다시 쓰기로 지운 획은 뒤늦은 펜 종료 이벤트로 복원되지 않는다", async () => {
  const { pointer, pen, curves } = await setup();
  pointer("down", 10);
  pen.clear();
  pointer("up", 25);
  assert.equal(curves.length, 0);
  assert.equal(pen.hasInk(), false);
});

test("마스크 밖과 저장 중 입력을 거르고 내보내기 전에 마지막 획을 끝낸다", async () => {
  const { pointer, canvas, pen, curves } = await setup();
  pointer("down", 0, { clientY: 0 });
  canvas.inert = true;
  pointer("down", 5);
  assert.equal(pen.hasInk(), false);
  canvas.inert = false;
  pointer("down", 5, { pointerType: "mouse" });
  pointer("move", 10, { pointerType: "mouse" });
  await pen.png();
  assert.deepEqual(curves.at(-1).slice(2), [20, 20]);
  pen.clear();
  assert.equal(pen.hasInk(), false);
});
