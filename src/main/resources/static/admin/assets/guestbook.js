// 기존 운영진 세션과 admin.js의 CSRF 발급·오류 처리를 함께 사용한다.
(() => {
  const api = "/api/v1/admin/guestbook";
  const byId = id => document.getElementById(id);
  const panel = byId("guestbook-admin");
  const list = byId("guestbook-list");
  const status = message => showStatus("guestbook-status", message);
  let index = 0;
  let version = 0;

  async function deleteNote(id) {
    if (!csrf) await refreshCsrf();
    const response = await fetch(api + "/" + id, { method: "DELETE", headers: { [csrf.headerName]: csrf.token } });
    return readResponse(response);
  }

  function card(note) {
    const item = document.createElement("article");
    const image = new Image();
    image.alt = "방명록 " + note.id;
    image.src = api + "/" + note.id + "/image";
    const time = document.createElement("time");
    time.dateTime = note.createdAt;
    time.textContent = new Date(note.createdAt).toLocaleString("ko-KR", {
      timeZone: "Asia/Seoul", dateStyle: "short", timeStyle: "short"
    });
    const remove = document.createElement("button");
    remove.className = "text-button";
    remove.textContent = "삭제";
    remove.onclick = async () => {
      if (!confirm("이 메모를 갤러리와 저장소에서 삭제할까요? 삭제하면 복구할 수 없습니다.")) return;
      remove.disabled = true;
      try {
        await deleteNote(note.id);
        await load(index);
      } catch (error) {
        status(error.message + " 삭제가 완료되지 않았다면 다시 시도해 주세요.");
        remove.disabled = false;
      }
    };
    item.append(image, time, remove);
    return item;
  }

  async function load(page) {
    const current = ++version;
    try {
      const data = await readResponse(await fetch(api + "?page=" + page, { cache: "no-store" }));
      if (version !== current) return;
      if (page && page >= data.pages) return load(page - 1);
      index = page;
      status(data.total ? "전체 " + data.total + "개" : "아직 등록된 방명록이 없습니다.");
      list.replaceChildren(...data.notes.map(card));
      byId("guest-prev").disabled = page === 0;
      byId("guest-next").disabled = page + 1 >= data.pages;
      byId("guest-page").textContent = data.pages ? (page + 1) + " / " + data.pages : "";
    } catch (error) {
      status(error.message);
    }
  }

  byId("guest-prev").onclick = () => load(index - 1);
  byId("guest-next").onclick = () => load(index + 1);
  byId("guest-refresh").onclick = () => load(0);
  document.querySelector('a[href="#guestbook-admin"]').onclick = () => panel.open = true;
  panel.ontoggle = () => {
    if (panel.open) load(0);
  };
  if (location.hash === "#guestbook-admin") panel.open = true;
})();
