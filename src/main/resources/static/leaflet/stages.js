const links = document.querySelectorAll(".stage-nav a");
const stages = Array.from(links, link => document.querySelector(link.hash));
let selected = 0;

function markReadingPosition() {
  const readingLine = window.innerHeight * 0.35;
  const current = atPageEnd()
    ? stages.length - 1
    : Math.max(0, stages.findLastIndex(stage => stage.getBoundingClientRect().top <= readingLine));

  if (current === selected) return;
  links[selected].removeAttribute("aria-current");
  links[current].setAttribute("aria-current", "location");
  selected = current;
}

window.addEventListener("scroll", markReadingPosition, { passive: true });
window.addEventListener("resize", markReadingPosition);
window.addEventListener("pageshow", markReadingPosition);

const screenDuration = 25_000;
const edgeDelay = 5_000;
const resumeDelay = 4_000;
const reducedMotion = window.matchMedia("(prefers-reduced-motion: reduce)");
const modeControl = document.querySelector(".scroll-mode");
const guestbook = document.getElementById("guestbook");
const pointers = new Set();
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
  if (scrollMode === "manual" || document.hidden || guestbook.open || touching || pointers.size) return;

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
  for (const button of modeControl.querySelectorAll("button")) {
    button.setAttribute("aria-pressed", String(button.dataset.mode === mode));
  }
}

setScrollMode(scrollMode);
modeControl.hidden = false;
modeControl.addEventListener("click", event => {
  const button = event.target.closest("button");
  if (!button) return;
  setScrollMode(button.dataset.mode);
  scheduleAutoScroll({ delay: 0 });
});

function waitForIdle() {
  scheduleAutoScroll({ afterInput: true, delay: resumeDelay });
}

function pauseForInput(event) {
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
