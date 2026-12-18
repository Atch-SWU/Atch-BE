import { createPen } from "./ink.js";
import { request, retryPending, save } from "./queue.js";

const book = document.getElementById("guestbook");
const get = name => book.querySelector(".gb-" + name);
const detail = get("detail");
const canvas = book.querySelector("canvas");
const pen = createPen(canvas);
const status = get("status");
let returnAfterSave = false;
let screen;
let page = 0;
let pages = 0;
let revision = 0;
let saving = false;
let idle;
let toast;
let retryTimer;
let draftId;
let nextSave = 0;
let countdown;
const standardNotice = get("notice").textContent;

function updateSaveButton() {
  clearTimeout(countdown);
  if (screen !== "write" || !book.open) return;
  const seconds = Math.ceil((nextSave - Date.now()) / 1000);
  get("save").disabled = saving || seconds > 0;
  get("notice").textContent = seconds > 0
    ? "1분에 5개까지 저장할 수 있어요. " + seconds + "초 후 다시 저장해 주세요."
    : standardNotice;
  if (seconds > 0) countdown = setTimeout(updateSaveButton, 1000);
}

function notify(text) {
  clearTimeout(toast);
  status.textContent = text;
  status.hidden = false;
  toast = setTimeout(() => status.hidden = true, 4500);
}

function fit() {
  book.style.setProperty("--gb-scale", Math.min(book.clientWidth / 1366, book.clientHeight / 1024));
}

function resetIdle() {
  clearTimeout(idle);
  if (!book.open || saving || (screen === "wall" && !returnAfterSave)) return;
  // 관람객이 필기 중 쉬더라도 자동 스크롤은 재개하지 않는다.
  idle = setTimeout(() => leave(true), screen === "write" ? 180000 : 15000);
}

function show(name) {
  screen = name;
  for (const section of ["welcome", "write", "wall"]) get(section).hidden = name !== section;
  get("gallery").hidden = name !== "welcome";
  get("compose").hidden = name !== "wall";
  status.hidden = true;
  updateSaveButton();
  resetIdle();
}

function leave(idleReturn = false) {
  if (saving) return;
  if (!idleReturn && screen === "write" && pen.hasInk() && !confirm("저장하지 않은 메모를 지우고 표지로 돌아갈까요?")) {
    resetIdle();
    return;
  }
  revision++;
  clearTimeout(idle);
  clearTimeout(countdown);
  pen.clear();
  detail.close();
  book.close();
  if (location.hash === "#guestbook") history.replaceState(null, "", location.pathname + location.search);
}

function openBook() {
  if (book.open) return;
  book.showModal();
  book.dispatchEvent(new Event("guestbook:open"));
  fit();
  revision++;
  show("welcome");
  sync();
}

async function sync(attempt = 0) {
  clearTimeout(retryTimer);
  const result = await retryPending();
  if (result.count && book.open && screen === "wall" && !detail.open) await gallery(0);
  if (result.count && book.open) notify("전송을 기다리던 메모 " + result.count + "개를 공개했어요.");
  if (result.failed && book.open) notify("삭제되었거나 등록할 수 없는 메모 " + result.failed + "개를 제외했어요.");
  if (result.retryAfter) {
    nextSave = Date.now() + result.retryAfter * 1000;
    updateSaveButton();
    retryTimer = setTimeout(() => sync(), result.retryAfter * 1000);
  } else if (result.pending) {
    const next = result.count ? 0 : attempt + 1;
    if (next <= 3) retryTimer = setTimeout(() => sync(next), result.count ? 1000 : next * 20000);
  }
}

function makeSlot(note, i, popId) {
  const button = document.createElement("button");
  button.className = "gb-slot" + (note.id === popId ? " gb-pop" : "");
  button.style.left = (113.5 + i % 3 * 415) + "px";
  button.style.top = (199 + Math.floor(i / 3) * 373.5) + "px";
  const image = new Image();
  image.alt = "손글씨 방명록 " + note.id + " 크게 보기";
  image.src = "/api/v1/guestbook/" + note.id + "/image";
  image.onerror = () => {
    if (button.isConnected) notify("메모를 불러오지 못했어요. 갤러리를 다시 열어 주세요.");
  };
  button.append(image);
  button.onclick = () => {
    if (swiped) return;
    detail.querySelector("img").src = image.src;
    detail.showModal();
    resetIdle();
  };
  return button;
}

function pager() {
  const dots = get("pages");
  dots.replaceChildren();
  get("prev").hidden = get("next").hidden = pages < 2;
  get("prev").disabled = page === 0;
  get("next").disabled = page >= pages - 1;
  if (pages === 0) dots.textContent = "아직 남겨진 방명록이 없어요.";
  if (pages > 12) dots.textContent = (page + 1) + " / " + pages;
  else if (pages > 1) {
    for (let i = 0; i < pages; i++) {
      const dot = document.createElement("button");
      dot.setAttribute("aria-label", (i + 1) + "쪽");
      if (page === i) dot.setAttribute("aria-current", "page");
      dot.onclick = () => gallery(i);
      dots.append(dot);
    }
  }
}

async function gallery(index, popId) {
  const version = ++revision;
  returnAfterSave = popId != null;
  show("wall");
  get("slots").replaceChildren();
  get("prev").hidden = get("next").hidden = true;
  get("pages").textContent = "불러오는 중…";
  try {
    const response = await request("?page=" + index);
    if (version !== revision) return;
    pages = response.pages;
    if (index && index >= pages) return gallery(Math.max(0, pages - 1));
    page = index;
    get("slots").replaceChildren(...response.notes.map((note, i) => makeSlot(note, i, popId)));
    pager();
  } catch {
    if (version !== revision) return;
    const retry = document.createElement("button");
    retry.textContent = "연결을 확인하고 다시 불러오기";
    retry.className = "gb-retry";
    retry.onclick = () => gallery(index);
    get("pages").replaceChildren(retry);
  }
}

async function compose() {
  const version = ++revision;
  try {
    await pen.prepare();
    if (version !== revision) return;
    pen.clear();
    draftId = crypto.randomUUID();
    show("write");
  } catch {
    notify("메모지를 불러올 수 없어요. 다시 시도해 주세요.");
  }
}

get("save").onclick = async () => {
  if (saving) return;
  if (!pen.hasInk()) return notify("메모지 안에 손글씨를 남겨 주세요.");
  saving = canvas.inert = get("save").disabled = get("reset").disabled = true;
  clearTimeout(idle);
  notify("저장하고 있어요…");
  try {
    const result = await save(draftId, await pen.png());
    pen.clear();
    if (result.pending) {
      show("welcome");
      notify("기기에 보관했어요. 인터넷이 연결되면 갤러리에 게시합니다.");
      clearTimeout(retryTimer);
      retryTimer = setTimeout(() => sync(1), 20000);
    } else {
      gallery(0, result.id);
    }
  } catch (error) {
    if (error.retryAfter) {
      nextSave = Date.now() + error.retryAfter * 1000;
      status.hidden = true;
    } else {
      notify(error.message);
    }
  } finally {
    saving = canvas.inert = get("reset").disabled = false;
    updateSaveButton();
    resetIdle();
  }
};

let startX;
let swiped = false;
get("wall").addEventListener("pointerdown", event => {
  startX = event.clientX;
  swiped = false;
});
get("wall").addEventListener("pointerup", event => {
  const dx = event.clientX - startX;
  if (Math.abs(dx) > 70) {
    swiped = true;
    const next = page + (dx < 0 ? 1 : -1);
    if (next >= 0 && next < pages) gallery(next);
  }
});
get("back").onclick = () => leave();
get("gallery").onclick = () => gallery(0);
get("plus").onclick = get("compose").onclick = compose;
get("reset").onclick = () => {
  pen.clear();
  draftId = crypto.randomUUID();
};
get("prev").onclick = () => gallery(page - 1);
get("next").onclick = () => gallery(page + 1);
detail.onclick = () => detail.close();
book.addEventListener("cancel", event => {
  if (event.target === book) {
    event.preventDefault();
    leave();
  }
});
for (const type of ["pointerdown", "pointerup", "keydown"]) book.addEventListener(type, resetIdle);
// 긴 획을 쓰는 동안에도 표지로 돌아가지 않도록 초당 한 번만 타이머를 갱신한다.
let lastMove = -Infinity;
function keepWriting(event) {
  if (event.timeStamp - lastMove < 1000) return;
  lastMove = event.timeStamp;
  resetIdle();
}
book.addEventListener("pointermove", event => { if (event.buttons) keepWriting(event); });
canvas.addEventListener("touchmove", keepWriting, { passive: true });
canvas.addEventListener("touchend", keepWriting, { passive: true });
window.addEventListener("resize", fit);
window.addEventListener("online", () => sync());
document.querySelector('a[href="#guestbook"]').onclick = event => {
  event.preventDefault();
  openBook();
};
if (location.hash === "#guestbook") openBook();
else sync();
