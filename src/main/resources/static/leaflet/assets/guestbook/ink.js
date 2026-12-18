// 원본 1161 × 1039 메모지에 펜과 마우스만 그린다. 손바닥은 무시한다.
export function createPen(canvas) {
  const context = canvas.getContext("2d");
  const mask = new Image();
  mask.src = new URL("mask.png", import.meta.url).href;
  let alpha;
  let stroke = null;
  let bounds;
  let started = false;

  async function prepare() {
    if (alpha) return;
    await mask.decode();
    const layer = document.createElement("canvas");
    layer.width = canvas.width;
    layer.height = canvas.height;
    const c = layer.getContext("2d");
    c.drawImage(mask, 0, 0);
    alpha = c.getImageData(0, 0, canvas.width, canvas.height).data;
  }

  // 획이 시작될 때 한 번 측정한다. 화면 회전으로 배율이 바뀌면 다시 측정한다.
  window.addEventListener("resize", () => { bounds = null; });
  function point(input) {
    bounds ??= canvas.getBoundingClientRect();
    return {
      x: (input.clientX - bounds.left) * canvas.width / bounds.width,
      y: (input.clientY - bounds.top) * canvas.height / bounds.height
    };
  }

  const pressure = (input, fallback) => Math.min(1, input.pressure || input.force || fallback);
  const weight = pressure => 8 * (.35 + pressure * 1.3);

  function begin(input, source) {
    if (!alpha || canvas.inert || stroke) return false;
    bounds = canvas.getBoundingClientRect();
    const p = point(input);
    const x = Math.floor(p.x);
    const y = Math.floor(p.y);
    if (x < 0 || x >= canvas.width || y < 0 || y >= canvas.height ||
        alpha[(y * canvas.width + x) * 4 + 3] <= 120) return false;
    stroke = { ...source, previous: p, midpoint: p, pressure: pressure(input, .5) };
    started = true;
    context.fillStyle = context.strokeStyle = "#1f1f21";
    context.lineCap = context.lineJoin = "round";
    context.beginPath();
    context.arc(p.x, p.y, weight(stroke.pressure) / 2, 0, Math.PI * 2);
    context.fill();
    return true;
  }

  // 한 번에 전달된 중간 좌표를 모두 쓰되 경로는 한 번만 그린다.
  function move(samples) {
    context.beginPath();
    context.moveTo(stroke.midpoint.x, stroke.midpoint.y);
    for (const sample of samples) {
      const p = point(sample);
      const previous = stroke.previous;
      stroke.pressure += .35 * (pressure(sample, stroke.pressure) - stroke.pressure);
      stroke.midpoint = { x: (previous.x + p.x) / 2, y: (previous.y + p.y) / 2 };
      context.quadraticCurveTo(previous.x, previous.y, stroke.midpoint.x, stroke.midpoint.y);
      stroke.previous = p;
    }
    context.lineWidth = weight(stroke.pressure);
    context.stroke();
  }

  function finish(release) {
    if (!stroke) return;
    // 이동 이벤트 없이 펜을 뗀 짧은 획도 보존한다. 취소 좌표는 이어 그리지 않는다.
    const { midpoint, previous } = stroke;
    const end = release ? point(release) : previous;
    context.lineWidth = weight(stroke.pressure);
    context.beginPath();
    context.moveTo(midpoint.x, midpoint.y);
    context.quadraticCurveTo(previous.x, previous.y, end.x, end.y);
    context.stroke();
    stroke = null;
  }

  canvas.addEventListener("pointerdown", event => {
    if (event.pointerType === "touch" || event.button !== 0) return;
    // 이전 펜의 종료 신호가 누락돼도 다음 획과 연결하거나 다음 입력을 막지 않는다.
    const pen = event.pointerType === "pen";
    if (pen && stroke?.pen) finish();
    if (!begin(event, { pointerId: event.pointerId, pen })) return;
    event.preventDefault();
    canvas.setPointerCapture(event.pointerId);
  });
  canvas.addEventListener("pointermove", event => {
    if (stroke?.pointerId !== event.pointerId) return;
    const samples = event.getCoalescedEvents?.();
    move(samples?.length ? samples : [event]);
  });
  for (const type of ["pointerup", "pointercancel", "lostpointercapture"]) {
    canvas.addEventListener(type, event => {
      if (stroke?.pointerId === event.pointerId) finish(type === "pointerup" ? event : null);
    });
  }

  // iPadOS 손글씨 입력과 경합하지 않게 메모지에서만 기본 터치 동작을 막는다.
  // 같은 펜에 두 종류의 이벤트가 오면 먼저 시작한 획 하나만 그린다.
  function handleTouch(event) {
    if (event.cancelable) event.preventDefault();
    for (const touch of event.changedTouches) {
      if (event.type === "touchstart") {
        if (touch.touchType !== "stylus") continue;
        if (stroke?.touchId != null) finish();
        begin(touch, { touchId: touch.identifier });
      } else if (stroke?.touchId === touch.identifier) {
        if (event.type === "touchmove") move([touch]);
        else finish(event.type === "touchend" ? touch : null);
      }
    }
  }
  for (const type of ["touchstart", "touchmove", "touchend", "touchcancel"]) {
    canvas.addEventListener(type, handleTouch, { passive: false });
  }
  window.addEventListener("blur", () => finish());

  return {
    prepare,
    hasInk: () => started,
    clear() {
      context.clearRect(0, 0, canvas.width, canvas.height);
      stroke = null;
      started = false;
    },
    png() {
      finish();
      return new Promise((resolve, reject) => {
        canvas.toBlob(blob => blob ? resolve(blob) : reject(new Error("이미지를 만들 수 없어요.")), "image/png");
      });
    }
  };
}
