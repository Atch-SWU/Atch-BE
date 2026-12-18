// 원본 1161 × 1039 메모지에 펜과 마우스만 그린다. 손바닥은 무시한다.
export function createPen(canvas) {
  const context = canvas.getContext("2d");
  const mask = new Image();
  mask.src = new URL("mask.png", import.meta.url).href;
  let alpha;
  let active = null;
  let previous;
  let midpoint;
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

  function point(event) {
    const rect = canvas.getBoundingClientRect();
    return {
      x: (event.clientX - rect.left) * canvas.width / rect.width,
      y: (event.clientY - rect.top) * canvas.height / rect.height,
      p: event.pressure || .5
    };
  }

  const weight = pressure => 8 * (.35 + pressure * 1.3);
  canvas.addEventListener("pointerdown", event => {
    if (!alpha || event.pointerType === "touch" || event.button !== 0 || active !== null || canvas.inert) return;
    const p = point(event);
    if (alpha[(Math.floor(p.y) * canvas.width + Math.floor(p.x)) * 4 + 3] <= 120) return;
    event.preventDefault();
    canvas.setPointerCapture(event.pointerId);
    active = event.pointerId;
    started = true;
    previous = midpoint = p;
    context.fillStyle = context.strokeStyle = "#1f1f21";
    context.lineCap = context.lineJoin = "round";
    context.beginPath();
    context.arc(p.x, p.y, weight(p.p) / 2, 0, Math.PI * 2);
    context.fill();
  });
  canvas.addEventListener("pointermove", event => {
    if (event.pointerId !== active) return;
    const samples = event.getCoalescedEvents?.();
    for (const sample of samples?.length ? samples : [event]) {
      const p = point(sample);
      context.lineWidth = weight((previous.p + p.p) / 2);
      context.beginPath();
      context.moveTo(midpoint.x, midpoint.y);
      midpoint = { x: (previous.x + p.x) / 2, y: (previous.y + p.y) / 2 };
      context.quadraticCurveTo(previous.x, previous.y, midpoint.x, midpoint.y);
      context.stroke();
      previous = p;
    }
  });
  function finish(event) {
    if (active !== event.pointerId) return;
    active = null;
    context.lineWidth = weight(previous.p);
    context.beginPath();
    context.moveTo(midpoint.x, midpoint.y);
    context.lineTo(previous.x, previous.y);
    context.stroke();
  }
  canvas.addEventListener("lostpointercapture", finish);
  canvas.addEventListener("pointerup", finish);
  canvas.addEventListener("pointercancel", finish);

  return {
    prepare,
    hasInk: () => started,
    clear() {
      context.clearRect(0, 0, canvas.width, canvas.height);
      active = null;
      started = false;
    },
    png() {
      return new Promise((resolve, reject) => {
        canvas.toBlob(blob => blob ? resolve(blob) : reject(new Error("이미지를 만들 수 없어요.")), "image/png");
      });
    }
  };
}
