const pageSize = 50;
let accessToken = null;
let refreshRequest = null;
let currentAccount = null;
let currentPage = 0;
let totalPages = 0;
let totalElements = 0;
let loadedUrls = [];
let currentView = "home";
let toastTimeout;

async function responsePayload(response, fallbackMessage) {
    let payload = {};
    try {
        if (response.status !== 204) {
            payload = await response.json();
        }
    } catch {
        payload = {};
    }

    if (!response.ok) {
        const validationMessage = payload.errors
            ? Object.values(payload.errors).join(" ")
            : "";
        throw new Error(validationMessage || payload.message || fallbackMessage);
    }

    return payload;
}

function isPublicAuthEndpoint(url) {
    const path = url.split("?")[0];
    return [
        "/api/v1/auth/register",
        "/api/v1/auth/login",
        "/api/v1/auth/refresh",
        "/api/v1/auth/logout"
    ].includes(path);
}

async function requestJson(url, options = {}, fallbackMessage = "Something went wrong.") {
    const headers = new Headers(options.headers || {});
    if (accessToken && url.startsWith("/api/v1/") && !isPublicAuthEndpoint(url)) {
        headers.set("Authorization", `Bearer ${accessToken}`);
    }

    const send = async () => {
        try {
            return await fetch(url, {
                credentials: "same-origin",
                ...options,
                headers
            });
        } catch {
            throw new Error("Could not reach Linkora. Check that the application is running.");
        }
    };

    let response;
    response = await send();
    if (response.status === 401 && accessToken && !isPublicAuthEndpoint(url)) {
        const refreshed = await refreshSession();
        if (!refreshed) {
            accessToken = null;
            currentAccount = null;
            loadedUrls = [];
            showAuth();
            document.getElementById("signin-feedback").textContent =
                "Your session expired. Please sign in again.";
            throw new Error("Your session expired. Please sign in again.");
        }
        headers.set("Authorization", `Bearer ${accessToken}`);
        response = await send();
    }

    return responsePayload(response, fallbackMessage);
}

async function refreshSession() {
    if (refreshRequest) {
        return refreshRequest;
    }

    refreshRequest = (async () => {
        let response;
        try {
            response = await fetch("/api/v1/auth/refresh", {
                method: "POST",
                credentials: "same-origin"
            });
        } catch {
            throw new Error("Could not reach Linkora. Check that the application is running.");
        }

        if (response.status === 401) {
            accessToken = null;
            return null;
        }

        const session = await responsePayload(response, "Could not refresh your session.");
        if (!session.accessToken || !session.user) {
            throw new Error("The server returned an incomplete session.");
        }
        accessToken = session.accessToken;
        currentAccount = session.user;
        return session;
    })();

    try {
        return await refreshRequest;
    } finally {
        refreshRequest = null;
    }
}

function setAccount(account) {
    currentAccount = account;
    currentPage = 0;
    showDashboard();
}

function showAuth() {
    document.getElementById("auth-screen").hidden = false;
    document.getElementById("app-shell").hidden = true;
}

function showDashboard() {
    document.getElementById("auth-screen").hidden = true;
    document.getElementById("app-shell").hidden = false;

    const name = currentAccount.displayName;
    document.getElementById("sidebar-name").textContent = name;
    document.getElementById("welcome-name").textContent = name.split(/\s+/)[0];
    document.getElementById("sidebar-avatar").textContent = name.charAt(0).toUpperCase();
    document.getElementById("topbar-avatar").textContent = name.charAt(0).toUpperCase();
    loadUrls();
}

function setAuthMode(mode) {
    const signingIn = mode === "signin";
    document.getElementById("signin-panel").hidden = !signingIn;
    document.getElementById("signup-panel").hidden = signingIn;
    document.getElementById("signin-feedback").textContent = "";
    document.getElementById("signup-feedback").textContent = "";
}

async function signUp(event) {
    event.preventDefault();
    const form = event.currentTarget;
    const submitButton = form.querySelector("button[type=submit]");
    const feedback = document.getElementById("signup-feedback");
    const formData = new FormData(form);
    submitButton.disabled = true;
    feedback.textContent = "";

    try {
        const account = await requestJson("/api/v1/auth/register", {
            method: "POST",
            headers: { "Content-Type": "application/json" },
            body: JSON.stringify({
                displayName: formData.get("displayName"),
                email: formData.get("email"),
                password: formData.get("password")
            })
        }, "Your account could not be created.");
        form.reset();
        setAuthMode("signin");
        document.getElementById("signin-email").value = account.email;
        document.getElementById("signin-feedback").textContent =
            "Your account is ready. Sign in to continue.";
    } catch (error) {
        feedback.textContent = error.message;
    } finally {
        submitButton.disabled = false;
    }
}

async function signIn(event) {
    event.preventDefault();
    const form = event.currentTarget;
    const submitButton = form.querySelector("button[type=submit]");
    const feedback = document.getElementById("signin-feedback");
    const formData = new FormData(form);
    submitButton.disabled = true;
    feedback.textContent = "";

    try {
        const session = await requestJson("/api/v1/auth/login", {
            method: "POST",
            headers: { "Content-Type": "application/json" },
            body: JSON.stringify({
                email: formData.get("email"),
                password: formData.get("password")
            })
        }, "Sign in failed.");
        accessToken = session.accessToken;
        setAccount(session.user);
        form.reset();
        showToast(`Welcome back, ${session.user.displayName.split(/\s+/)[0]}.`);
    } catch (error) {
        feedback.textContent = error.message;
    } finally {
        submitButton.disabled = false;
    }
}

async function signOut() {
    try {
        await requestJson("/api/v1/auth/logout", { method: "POST" }, "Could not sign out.");
        accessToken = null;
        currentAccount = null;
        loadedUrls = [];
        showAuth();
    } catch (error) {
        showToast(error.message);
    }
}

function setView(view) {
    const changed = currentView !== view;
    currentView = view;
    const isHome = view === "home";
    const isDeleted = view === "deleted";

    document.getElementById("welcome-row").hidden = !isHome;
    document.getElementById("stats-grid").hidden = !isHome;
    document.getElementById("create-section").hidden = !isHome;
    document.getElementById("page-eyebrow").textContent = isHome
        ? "YOUR LINK WORKSPACE"
        : isDeleted ? "RECOVERY" : "EVERY LINK, IN ONE PLACE";
    document.getElementById("page-title").textContent = isHome
        ? "Home"
        : isDeleted ? "Recently deleted" : "Your links";
    document.getElementById("page-subtitle").textContent = isHome
        ? "A little more clarity for every link you share."
        : isDeleted
            ? "Restore a link when you need it. Deleted codes stay reserved."
            : "Browse and manage the links owned by your account.";
    document.getElementById("links-eyebrow").textContent = isHome
        ? "FRESH FROM YOUR WORKSPACE"
        : isDeleted ? "KEPT SAFE FOR RECOVERY" : "LINK LIBRARY";
    document.getElementById("links-heading").textContent = isHome
        ? "Your links"
        : isDeleted ? "Deleted links" : "All links";
    document.getElementById("view-all-button").hidden = !isHome;
    document.querySelectorAll(".nav-item").forEach(button => {
        button.classList.toggle("is-active", button.dataset.view === view);
    });

    if (changed) {
        currentPage = 0;
        loadUrls(0);
    } else {
        renderUrls();
    }
}

async function createUrl(event) {
    event.preventDefault();
    const form = event.currentTarget;
    const submitButton = document.getElementById("create-submit");
    const formData = new FormData(form);
    const name = String(formData.get("name") || "").trim();
    const url = String(formData.get("url") || "").trim();
    const customAlias = String(formData.get("customAlias") || "").trim();
    const expiryValue = String(formData.get("expiresAt") || "");
    submitButton.disabled = true;

    try {
        const expiresAt = expiryValue ? new Date(expiryValue).toISOString() : null;
        const response = await requestJson("/api/v1/url", {
            method: "POST",
            headers: { "Content-Type": "application/json" },
            body: JSON.stringify({
                name: name || new URL(url).hostname,
                url,
                customAlias: customAlias || null,
                expiresAt
            })
        }, "The link could not be created.");
        form.reset();

        const shortUrl = new URL(`/${response.shortCode}`, window.location.origin).href;
        const linkElement = document.getElementById("created-link-url");
        linkElement.href = shortUrl;
        linkElement.textContent = shortUrl;
        document.getElementById("created-link").hidden = false;
        document.getElementById("copy-created-link").onclick = () => copyLink(shortUrl);
        showToast("Your short link is ready to share.");
        currentPage = 0;
        await loadUrls(0);
    } catch (error) {
        showToast(error.message);
    } finally {
        submitButton.disabled = false;
    }
}

async function deleteUrl(id) {
    if (!window.confirm("Move this link to Recently deleted? Its code will stay reserved.")) {
        return;
    }

    try {
        await requestJson(`/api/v1/url/delete/${id}`, { method: "DELETE" }, "The link could not be deleted.");
        showToast("Link moved to Recently deleted.");
        await loadUrls(currentPage);
    } catch (error) {
        showToast(error.message);
    }
}

async function restoreUrl(id) {
    try {
        await requestJson(`/api/v1/url/restore/${id}`, { method: "POST" }, "The link could not be restored.");
        showToast("Link restored.");
        await loadUrls(currentPage);
    } catch (error) {
        showToast(error.message);
    }
}

async function loadUrls(page = currentPage) {
    const container = document.getElementById("url-list");
    container.innerHTML = '<div class="loading-state"><span class="loader"></span> Gathering your links...</div>';
    const endpoint = currentView === "deleted" ? "/api/v1/url/deleted" : "/api/v1/url";

    try {
        const pageData = await requestJson(`${endpoint}?page=${page}&size=${pageSize}`, {}, "Links could not be loaded.");
        loadedUrls = Array.isArray(pageData) ? pageData : pageData.content;
        currentPage = Array.isArray(pageData) ? page : pageData.number;
        totalPages = Array.isArray(pageData) ? 1 : pageData.totalPages;
        totalElements = Array.isArray(pageData) ? loadedUrls.length : pageData.totalElements;
        document.getElementById("total-links").textContent = totalElements.toLocaleString();
        document.getElementById("page-links").textContent = loadedUrls.length.toLocaleString();
        renderUrls();
        updatePagination();
    } catch (error) {
        container.innerHTML = "";
        const message = document.createElement("p");
        message.className = "empty-state";
        message.textContent = error.message;
        container.appendChild(message);
    }
}

function formatLinkDate(value) {
    return new Intl.DateTimeFormat(undefined, { dateStyle: "medium", timeStyle: "short" })
        .format(new Date(value));
}

function renderUrls() {
    const container = document.getElementById("url-list");
    const template = document.getElementById("url-card-template");
    const query = document.getElementById("links-search").value.trim().toLowerCase();
    const isDeleted = currentView === "deleted";
    const matchingUrls = loadedUrls.filter(url =>
        `${url.name} ${url.url} ${url.shortCode}`.toLowerCase().includes(query));
    const visibleUrls = currentView === "home" ? matchingUrls.slice(0, 5) : matchingUrls;

    container.innerHTML = "";
    if (!visibleUrls.length) {
        const emptyState = document.createElement("div");
        emptyState.className = "empty-state";
        const heading = document.createElement("strong");
        heading.textContent = query
            ? "No links match that search"
            : isDeleted ? "Nothing to restore" : "Your next link starts here";
        const description = document.createElement("p");
        description.textContent = query
            ? "Try another name, destination, or short code."
            : isDeleted
                ? "Links you delete will stay here until you restore them."
                : "Create a short link and it will show up here, ready to share.";
        emptyState.append(heading, description);
        if (!query && currentView === "home") {
            const createButton = document.createElement("button");
            createButton.className = "button button-primary";
            createButton.type = "button";
            createButton.textContent = "Create your first link";
            createButton.addEventListener("click", () =>
                document.getElementById("url-input").focus());
            emptyState.appendChild(createButton);
        }
        container.appendChild(emptyState);
        updatePagination();
        return;
    }

    visibleUrls.forEach(url => {
        const card = template.content.cloneNode(true);
        const shortUrl = new URL(`/${url.shortCode}`, window.location.origin).href;
        card.querySelector(".url-name").textContent = url.name || "Untitled link";
        card.querySelector(".original-url").textContent = url.url;
        const expiration = url.expiresAt
            ? (new Date(url.expiresAt) <= new Date()
                ? `Expired ${formatLinkDate(url.expiresAt)}`
                : `Expires ${formatLinkDate(url.expiresAt)}`)
            : "Never expires";
        card.querySelector(".url-meta").textContent =
            `Created ${formatLinkDate(url.createdAt)} · ${isDeleted ? "Deleted" : expiration}`;

        const shortUrlLink = card.querySelector(".short-url");
        shortUrlLink.href = shortUrl;
        shortUrlLink.textContent = shortUrl;
        card.querySelector(".copy-btn").hidden = isDeleted;
        card.querySelector(".delete-btn").hidden = isDeleted;
        card.querySelector(".restore-btn").hidden = !isDeleted;
        card.querySelector(".copy-btn").addEventListener("click", () => copyLink(shortUrl));
        card.querySelector(".delete-btn").addEventListener("click", () => deleteUrl(url.id));
        card.querySelector(".restore-btn").addEventListener("click", () => restoreUrl(url.id));
        container.appendChild(card);
    });

    updatePagination();
}

function updatePagination() {
    const prevButton = document.getElementById("prev-page");
    const nextButton = document.getElementById("next-page");
    const pageInfo = document.getElementById("page-info");
    const pagination = document.querySelector(".pagination");
    const isHome = currentView === "home";
    const isSearching = Boolean(document.getElementById("links-search").value.trim());

    pagination.hidden = isHome || isSearching;
    prevButton.disabled = currentPage <= 0;
    nextButton.disabled = totalPages === 0 || currentPage >= totalPages - 1;
    pageInfo.textContent = totalPages === 0
        ? "No pages"
        : `Page ${currentPage + 1} of ${totalPages}`;
}

async function copyLink(link) {
    try {
        await navigator.clipboard.writeText(link);
        showToast("Short link copied.");
    } catch {
        showToast("Could not copy the link. You can copy it from the link list.");
    }
}

function showToast(message) {
    const toast = document.getElementById("toast");
    toast.textContent = message;
    toast.classList.add("is-visible");
    window.clearTimeout(toastTimeout);
    toastTimeout = window.setTimeout(() => toast.classList.remove("is-visible"), 3200);
}

async function initialize() {
    document.querySelectorAll("[data-auth-mode]").forEach(button => {
        button.addEventListener("click", () => setAuthMode(button.dataset.authMode));
    });
    document.getElementById("signin-form").addEventListener("submit", signIn);
    document.getElementById("signup-form").addEventListener("submit", signUp);
    document.getElementById("create-form").addEventListener("submit", createUrl);
    document.getElementById("signout-button").addEventListener("click", signOut);
    document.querySelectorAll(".nav-item").forEach(button => {
        button.addEventListener("click", () => setView(button.dataset.view));
    });
    document.getElementById("create-nav-button").addEventListener("click", () => {
        setView("home");
        document.getElementById("url-input").focus();
    });
    document.getElementById("heading-create").addEventListener("click", () => {
        setView("home");
        document.getElementById("url-input").focus();
    });
    document.getElementById("view-all-button").addEventListener("click", () => setView("links"));
    document.getElementById("prev-page").addEventListener("click", () => loadUrls(currentPage - 1));
    document.getElementById("next-page").addEventListener("click", () => loadUrls(currentPage + 1));
    document.getElementById("links-search").addEventListener("input", event => {
        if (event.currentTarget.value.trim() && currentView !== "links") {
            setView("links");
        } else {
            renderUrls();
        }
    });
    document.addEventListener("keydown", event => {
        if (event.key === "/" && !["INPUT", "TEXTAREA"].includes(document.activeElement.tagName)) {
            event.preventDefault();
            document.getElementById("links-search").focus();
        }
    });

    try {
        const session = await refreshSession();
        if (session) {
            setAccount(session.user);
            return;
        }
        showAuth();
    } catch (error) {
        showAuth();
        document.getElementById("signin-feedback").textContent = error.message;
    }
}

window.addEventListener("DOMContentLoaded", initialize);
