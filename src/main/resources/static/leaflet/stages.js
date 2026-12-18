const links = document.querySelectorAll(".stage-nav a");
const stages = Array.from(links, link => document.querySelector(link.hash));
const backToCover = document.querySelector(".back-to-cover");
const qrPreview = document.getElementById("qr-preview");
let selected = 0;

function updateCoverLink() {
  backToCover.hidden = scrollMode !== "manual" || selected !== stages.length - 1;
}

function markReadingPosition() {
  const readingLine = window.innerHeight * 0.35;
  const current = atPageEnd()
    ? stages.length - 1
    : Math.max(0, stages.findLastIndex(stage => stage.getBoundingClientRect().top <= readingLine));

  if (current === selected) return;
  links[selected].removeAttribute("aria-current");
  links[current].setAttribute("aria-current", "location");
  selected = current;
  updateCoverLink();
}

window.addEventListener("scroll", markReadingPosition, { passive: true });
window.addEventListener("resize", markReadingPosition);
window.addEventListener("pageshow", markReadingPosition);

const baseDuration = 25_000;
const edgeDelay = 5_000;
const resumeDelay = 4_000;
const reducedMotion = window.matchMedia("(prefers-reduced-motion: reduce)");
const modeControl = document.querySelector(".scroll-mode");
const autoButton = modeControl.querySelector('[data-mode="auto"]');
const speedDialog = document.getElementById("scroll-speed");
const speedRange = document.getElementById("speed-range");
const speedKey = "atch.leaflet.scrollSpeed";
const guestbook = document.getElementById("guestbook");
const pointers = new Set();
let screenDuration = baseDuration;
let scrollMode = reducedMotion.matches ? "manual" : "auto";
let touching = false;
let waitingForIdle = false;
let timer;
let frame;

function scrollLimit() {
  return document.documentElement.scrollHeight - window.innerHeight;
}

function atPageEnd() {
  return window.scrollY >= scrollLimit() - 1;
}

function scheduleAutoScroll({ afterInput = false, delay = edgeDelay } = {}) {
  clearTimeout(timer);
  cancelAnimationFrame(frame);
  waitingForIdle = false;
  if (scrollMode === "manual" || document.hidden || touching || pointers.size) return;
  if (guestbook.open || qrPreview.open || speedDialog.open) return;

  waitingForIdle = afterInput;
  timer = setTimeout(startAutoScroll, atPageEnd() ? edgeDelay : delay);
}

function startAutoScroll() {
  waitingForIdle = false;
  if (scrollLimit() <= 0) return;
  if (atPageEnd()) {
    window.scrollTo({ top: 0, behavior: "instant" });
    scheduleAutoScroll();
    return;
  }

  // 소수점 이동량을 누적해 화면 주사율이나 픽셀 반올림에 따라 속도가 달라지지 않게 한다.
  let position = window.scrollY;
  let previousTime;
  function advance(now) {
    const elapsed = Math.min(now - (previousTime ?? now), 100);
    previousTime = now;
    const bottom = scrollLimit();
    position = Math.min(bottom, position + window.innerHeight * elapsed / screenDuration);
    window.scrollTo({ top: position, behavior: "instant" });
    if (position >= bottom) scheduleAutoScroll();
    else frame = requestAnimationFrame(advance);
  }
  frame = requestAnimationFrame(advance);
}

function setScrollMode(mode) {
  scrollMode = mode;
  updateCoverLink();
  for (const button of modeControl.querySelectorAll("button")) {
    button.setAttribute("aria-pressed", String(button.dataset.mode === mode));
  }
}

function updateSpeed() {
  const speed = speedRange.valueAsNumber;
  screenDuration = baseDuration / speed;
  const rate = speed.toFixed(1) + "배";
  const duration = "한 화면 " + Number((screenDuration / 1000).toFixed(1)) + "초";
  document.getElementById("speed-rate").textContent = rate;
  document.getElementById("speed-duration").textContent = duration;
  speedRange.setAttribute("aria-valuetext", rate + ", " + duration);
}

function saveSpeed() {
  try {
    localStorage.setItem(speedKey, speedRange.value);
  } catch {
    // 저장소가 차단돼도 현재 화면에서는 선택한 속도를 유지한다.
  }
}

try {
  const saved = Number(localStorage.getItem(speedKey));
  if (saved >= Number(speedRange.min) && saved <= Number(speedRange.max)) speedRange.value = String(saved);
} catch {
  // 저장된 값을 읽지 못하면 기본 속도로 시작한다.
}
updateSpeed();
speedRange.addEventListener("input", updateSpeed);
speedRange.addEventListener("change", saveSpeed);
document.getElementById("speed-reset").addEventListener("click", () => {
  speedRange.value = speedRange.defaultValue;
  updateSpeed();
  saveSpeed();
});

function openSpeedDialog() {
  speedDialog.showModal();
  scheduleAutoScroll();
}

// 길게 누른 손을 떼거나 드래그를 끝낼 때 발생하는 클릭은 모드를 바꾸지 않는다.
let speedPress;
let skipAutoClick = false;
function cancelSpeedPress() {
  if (!speedPress) return;
  clearTimeout(speedPress.timer);
  speedPress = null;
}

autoButton.addEventListener("pointerdown", event => {
  if (event.button !== 0 || !event.isPrimary) return;
  skipAutoClick = false;
  const timer = setTimeout(() => {
    speedPress = null;
    skipAutoClick = true;
    openSpeedDialog();
  }, 600);
  speedPress = { id: event.pointerId, x: event.clientX, y: event.clientY, timer };
});
window.addEventListener("pointermove", event => {
  if (speedPress?.id !== event.pointerId) return;
  if (Math.hypot(event.clientX - speedPress.x, event.clientY - speedPress.y) > 10) {
    skipAutoClick = true;
    cancelSpeedPress();
  }
}, { passive: true });
window.addEventListener("blur", cancelSpeedPress);
autoButton.addEventListener("contextmenu", event => event.preventDefault());
autoButton.addEventListener("keydown", event => {
  if (event.key !== "ArrowDown") return;
  event.preventDefault();
  openSpeedDialog();
});

// 설정을 연 손가락이 아닌, 새로 바깥을 누른 경우에만 닫는다.
let pressedBackdrop = false;
speedDialog.addEventListener("pointerdown", event => {
  pressedBackdrop = event.target === speedDialog;
});
speedDialog.addEventListener("click", event => {
  if ((pressedBackdrop && event.target === speedDialog) || event.target.closest(".dialog-close")) {
    speedDialog.close();
  }
});
speedDialog.addEventListener("close", () => {
  pressedBackdrop = false;
  waitForIdle();
});

setScrollMode(scrollMode);
modeControl.hidden = false;
modeControl.addEventListener("click", event => {
  const button = event.target.closest("button");
  if (!button) return;
  if (button === autoButton && (speedDialog.open || (skipAutoClick && event.detail))) return;
  setScrollMode(button.dataset.mode);
  scheduleAutoScroll({ delay: 0 });
});

function waitForIdle() {
  scheduleAutoScroll({ afterInput: true, delay: resumeDelay });
}

// QR을 닫으면 읽던 위치에서 기존 모드대로 이어 간다.
document.querySelector(".download").addEventListener("click", () => {
  qrPreview.showModal();
  scheduleAutoScroll();
});
qrPreview.addEventListener("click", event => {
  if (event.target === qrPreview || event.target.closest(".dialog-close")) qrPreview.close();
});
qrPreview.addEventListener("close", waitForIdle);

function pauseForInput(event) {
  if (speedPress && (event.type === "pointerup" || event.type === "pointercancel" ||
    (event.type === "pointerdown" && event.pointerId !== speedPress.id))) cancelSpeedPress();
  if (event.type === "pointerdown") pointers.add(event.pointerId);
  if (event.type === "pointerup" || event.type === "pointercancel") pointers.delete(event.pointerId);
  // 손으로 스크롤을 시작하면 pointercancel이 먼저 와도 손을 떼기 전까지 기다린다.
  if (event.touches) touching = event.touches.length > 0;
  waitForIdle();
}

for (const type of ["touchstart", "touchend", "touchcancel", "pointerdown", "pointerup",
  "pointercancel", "wheel", "keydown", "hashchange"]) {
  window.addEventListener(type, pauseForInput, { passive: true });
}

// 관성 스크롤이나 목차 이동이 끝난 시점부터 재개 시간을 센다.
window.addEventListener("scroll", () => {
  if (waitingForIdle) waitForIdle();
}, { passive: true });

document.addEventListener("visibilitychange", () => {
  cancelSpeedPress();
  pointers.clear();
  touching = false;
  scheduleAutoScroll();
});
reducedMotion.addEventListener("change", () => {
  if (reducedMotion.matches) {
    setScrollMode("manual");
    scheduleAutoScroll();
  }
});
window.addEventListener("pageshow", () => scheduleAutoScroll());
guestbook.addEventListener("guestbook:open", () => scheduleAutoScroll());
guestbook.addEventListener("close", () => {
  pointers.clear();
  touching = false;
  window.scrollTo({ top: 0, behavior: "instant" });
  scheduleAutoScroll();
});
