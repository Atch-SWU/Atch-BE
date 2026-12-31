const book = document.getElementById("guestbook");
const get = name => book.querySelector(".gb-" + name);
const detail = get("detail");
const status = get("status");
let page = 0;
let pages = 0;
let revision = 0;
let toast;

function notify(text) {
  clearTimeout(toast);
  status.textContent = text;
  status.hidden = false;
  toast = setTimeout(() => status.hidden = true, 4500);
}

function fit() {
  book.style.setProperty("--gb-scale", Math.min(book.clientWidth / 1366, book.clientHeight / 1024));
}

function leave() {
  revision++;
  clearTimeout(toast);
  status.hidden = true;
  detail.close();
  book.close();
  if (location.hash === "#guestbook") history.replaceState(null, "", location.pathname + location.search);
}

function openBook() {
  if (book.open) return;
  book.showModal();
  book.dispatchEvent(new Event("guestbook:open"));
  fit();
  gallery(0);
}

function makeSlot(note, i) {
  const button = document.createElement("button");
  button.className = "gb-slot";
  button.style.left = (113.5 + i % 3 * 415) + "px";
  button.style.top = (199 + Math.floor(i / 3) * 373.5) + "px";
  const image = new Image();
  image.alt = "손글씨 방명록 " + note.id + " 크게 보기";
  image.src = "/api/v1/guestbook/" + note.id + "/image";
  image.onerror = () => {
    if (book.open && button.isConnected) notify("메모를 불러오지 못했어요. 갤러리를 다시 열어 주세요.");
  };
  button.append(image);
  button.onclick = () => {
    if (swiped) return;
    detail.querySelector("img").src = image.src;
    detail.showModal();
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

async function gallery(index) {
  const version = ++revision;
  status.hidden = true;
  get("slots").replaceChildren();
  get("prev").hidden = get("next").hidden = true;
  get("pages").textContent = "불러오는 중…";
  try {
    const result = await fetch("/api/v1/guestbook?page=" + index, {
      signal: AbortSignal.timeout(25000), cache: "no-store"
    });
    if (!result.ok) throw new Error();
    const response = await result.json();
    if (version !== revision) return;
    pages = response.pages;
    if (index && index >= pages) return gallery(Math.max(0, pages - 1));
    page = index;
    get("slots").replaceChildren(...response.notes.map(makeSlot));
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
get("back").onclick = leave;
get("prev").onclick = () => gallery(page - 1);
get("next").onclick = () => gallery(page + 1);
detail.onclick = () => detail.close();
book.addEventListener("cancel", event => {
  if (event.target === book) {
    event.preventDefault();
    leave();
  }
});
window.addEventListener("resize", fit);
document.querySelector('a[href="#guestbook"]').onclick = event => {
  event.preventDefault();
  openBook();
};
if (location.hash === "#guestbook") openBook();
