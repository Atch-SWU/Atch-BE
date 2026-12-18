const api = "/api/v1/guestbook";
export async function request(path, options = {}) {
  const controller = new AbortController();
  const timeout = setTimeout(() => controller.abort(), 25000);
  try {
    const res = await fetch(api + path, { ...options, signal: controller.signal, cache: "no-store" });
    const body = await res.json().catch(() => null);
    if (!res.ok || !body) {
      const error = new Error(body?.message || "서버에 연결할 수 없어요.");
      error.status = res.status;
      if (res.status === 429) error.retryAfter = Number(res.headers.get("Retry-After")) || 60;
      throw error;
    }
    return body;
  } finally {
    clearTimeout(timeout);
  }
}

// 서버 응답 전에는 전송 대기함에 원본과 요청 ID를 함께 보관한다.
function pending(action, mode = "readwrite") {
  return new Promise((resolve, reject) => {
    const open = indexedDB.open("atch-leaflet-guestbook", 1);
    open.onupgradeneeded = () => open.result.createObjectStore("pending", { keyPath: "id" });
    open.onerror = () => reject(open.error);
    open.onsuccess = () => {
      const db = open.result;
      try {
        const transaction = db.transaction("pending", mode);
        const query = action(transaction.objectStore("pending"));
        transaction.oncomplete = () => resolve(query.result);
        transaction.onabort = () => reject(transaction.error);
      } catch (error) {
        reject(error);
      } finally {
        db.close();
      }
    };
  });
}

// 탭과 새로고침 사이에 업로드 횟수만 공유한다. 저장소를 쓸 수 없으면 현재 페이지에서 유지한다.
let temporaryId;
function browserId() {
  const key = "atch-guestbook-browser";
  try {
    let id = localStorage.getItem(key);
    if (!id) {
      id = crypto.randomUUID();
      localStorage.setItem(key, id);
    }
    return id;
  } catch {
    return temporaryId ??= crypto.randomUUID();
  }
}

async function send(item) {
  const note = await request("", {
    method: "POST",
    headers: {
      "Content-Type": "image/png",
      "X-Request-Id": item.id,
      "X-Guestbook-Browser": browserId()
    },
    body: item.png
  });
  if (!note.id) throw new Error("저장 결과를 확인할 수 없어요.");
  return note;
}

function permanent(error) {
  return [400, 403, 409, 410, 413, 415].includes(error.status);
}

const remove = id => pending(store => store.delete(id)).catch(() => {});
let submitting = false;
export async function save(id, png) {
  const item = { id, png };
  submitting = true;
  const stored = await pending(store => store.put(item)).then(() => true, () => false);
  try {
    const note = await send(item);
    if (stored) await remove(item.id);
    return note;
  } catch (error) {
    // 직접 저장할 때는 제한된 메모를 자동 게시하지 않고 필기 화면에 남긴다.
    if (error.retryAfter || permanent(error)) {
      await remove(item.id);
      throw error;
    }
    if (!stored) throw new Error("저장하지 못했어요. 인터넷과 기기 저장 공간을 확인하고 다시 눌러 주세요.");
    return { pending: true };
  } finally {
    submitting = false;
  }
}

let flushing = false;
export async function retryPending() {
  if (flushing || submitting) return { count: 0, pending: true };
  flushing = true;
  let count = 0;
  let failed = 0;
  try {
    const items = await pending(store => store.getAll(undefined, 20), "readonly");
    for (const item of items) {
      try {
        await send(item);
        count++;
      } catch (error) {
        // 오프라인에서 이미 맡긴 메모는 다음 저장 가능 시각까지 보관한다.
        if (error.retryAfter) return { count, failed, pending: true, retryAfter: error.retryAfter };
        if (!permanent(error)) return { count, failed, pending: true };
        failed++;
      }
      await remove(item.id);
    }
    return { count, failed, pending: items.length === 20 };
  } catch {
    return { count, pending: true };
  } finally {
    flushing = false;
  }
}
