import "./foliate-js/view.js"
import { EPUB } from "./foliate-js/epub.js"

const ACTIVE_CLASS = "pp-readaloud-active"
const DIM_ROOT_CLASS = "pp-readaloud-dim"

let view = null
let currentConfig = {
  backgroundColor: "#FFFFFF",
  textColor: "#1A1A1A",
  fontFamily: "serif",
  fontSizePercent: 100,
  lineHeight: 1.5,
  marginPercent: 6,
  textAlign: "left",
  flow: "paginated",
  maxColumnCount: 1,
  hingeGapPx: 0,
  highlightStyle: "HIGHLIGHT",
  highlightColor: "#FFF176",
  underlineColor: "#FF6D00",
}

let activeSpanEl = null
let isProgrammaticNavigation = false
let lastLoadedHref = null

function notifyNative(method, payload) {
  try {
    const bridge = window.PagePortalNative
    if (!bridge || typeof bridge[method] !== "function") return
    if (payload === undefined) {
      bridge[method]()
    } else if (typeof payload === "string") {
      bridge[method](payload)
    } else {
      bridge[method](JSON.stringify(payload))
    }
  } catch (e) {
    console.error("PagePortalNative error:", method, e)
  }
}

function encodeEntryPath(entryPath) {
  return String(entryPath)
    .replace(/^\/+/, "")
    .split("/")
    .map((seg) => encodeURIComponent(seg))
    .join("/")
}

/**
 * Streams individual EPUB entries on-demand from native BookFilePathHandler (/book/manifest.json + /book/entry/...).
 * Avoids allocating 200MB-2GB ReadAloud EPUB archives into WebView JS RAM, eliminating OOM white screens.
 */
async function buildOnDemandEpubBook(manifestUrl) {
  const res = await fetch(manifestUrl)
  if (!res.ok) {
    throw new Error(`Failed to load EPUB manifest (HTTP ${res.status})`)
  }
  const manifest = await res.json()
  const rawEntries = manifest.entries || {}
  const entrySizes = new Map(Object.entries(rawEntries))
  const lowerEntryMap = new Map()
  for (const key of entrySizes.keys()) {
    const norm = key.replace(/\\/g, "/").replace(/^\.\//, "").replace(/^\/+/, "")
    lowerEntryMap.set(norm.toLowerCase(), key)
  }
  if (entrySizes.size === 0) {
    throw new Error("EPUB archive contains no readable entries")
  }

  const baseEntryUrl = manifestUrl.replace(/manifest\.json(\?.*)?$/, "entry/")

  const resolveKey = (name) => {
    if (!name) return null
    const clean = String(name).replace(/\\/g, "/").replace(/^\.\//, "").replace(/^\/+/, "")
    if (entrySizes.has(clean)) return clean
    try {
      const decoded = decodeURIComponent(clean)
      if (entrySizes.has(decoded)) return decoded
      const lowerDecoded = lowerEntryMap.get(decoded.toLowerCase())
      if (lowerDecoded) return lowerDecoded
    } catch (_) {}
    try {
      const encoded = encodeURI(clean)
      if (entrySizes.has(encoded)) return encoded
    } catch (_) {}
    const lower = lowerEntryMap.get(clean.toLowerCase())
    if (lower) return lower
    return null
  }

  const loader = {
    entries: Array.from(entrySizes.keys()).map((filename) => ({ filename })),
    loadText: async (name) => {
      const key = resolveKey(name)
      if (!key) return null
      const r = await fetch(`${baseEntryUrl}${encodeEntryPath(key)}`)
      if (!r.ok) return null
      return await r.text()
    },
    loadBlob: async (name, type) => {
      const key = resolveKey(name)
      if (!key) return null
      const r = await fetch(`${baseEntryUrl}${encodeEntryPath(key)}`)
      if (!r.ok) return null
      const blob = await r.blob()
      return type ? blob.slice(0, blob.size, type) : blob
    },
    getSize: (name) => {
      const key = resolveKey(name)
      return key ? entrySizes.get(key) ?? 0 : 0
    },
  }

  console.log(`[PagePortalReader] Manifest loaded (${entrySizes.size} entries); initializing EPUB...`)
  return await new EPUB(loader).init()
}

function buildContentCss(cfg) {
  const alignRule =
    cfg.textAlign === "justify"
      ? "text-align: justify !important;"
      : cfg.textAlign === "center"
      ? "text-align: center !important;"
      : "text-align: left !important;"

  const activeHighlightCss = (() => {
    switch (cfg.highlightStyle) {
      case "UNDERLINE":
        return `
          background-color: transparent !important;
          text-decoration: underline !important;
          text-decoration-color: ${cfg.underlineColor} !important;
          text-decoration-thickness: 2.5px !important;
          text-underline-offset: 3px !important;
        `
      case "PILL":
        return `
          background-color: ${cfg.highlightColor} !important;
          color: #111111 !important;
          border-radius: 6px !important;
          padding: 1px 4px !important;
        `
      case "DIM":
        return `
          opacity: 1 !important;
          color: ${cfg.textColor} !important;
          background-color: ${cfg.highlightColor}55 !important;
          border-radius: 3px !important;
        `
      default:
        return `
          background-color: ${cfg.highlightColor}99 !important;
          border-radius: 3px !important;
          box-decoration-break: clone;
          -webkit-box-decoration-break: clone;
        `
    }
  })()

  return `
    html, body {
      background-color: ${cfg.backgroundColor} !important;
      color: ${cfg.textColor} !important;
      font-family: ${cfg.fontFamily} !important;
      font-size: ${cfg.fontSizePercent}% !important;
      line-height: ${cfg.lineHeight} !important;
    }
    p, li, blockquote, dd {
      ${alignRule}
      line-height: ${cfg.lineHeight} !important;
    }
    a {
      color: #6B5CE7 !important;
    }
    img, svg, video {
      max-width: 100% !important;
      height: auto !important;
    }
    body.${DIM_ROOT_CLASS} p,
    body.${DIM_ROOT_CLASS} span {
      opacity: 0.42;
      transition: opacity 120ms ease;
    }
    body.${DIM_ROOT_CLASS} .${ACTIVE_CLASS},
    body.${DIM_ROOT_CLASS} .${ACTIVE_CLASS} * {
      opacity: 1 !important;
    }
    .${ACTIVE_CLASS} {
      ${activeHighlightCss}
      transition: background-color 120ms ease;
    }
  `
}

function applyRendererLayout(cfg) {
  document.documentElement.style.backgroundColor = cfg.backgroundColor
  document.body.style.backgroundColor = cfg.backgroundColor
  if (!view || !view.renderer) return

  const renderer = view.renderer
  renderer.setAttribute("flow", cfg.flow === "scrolled" ? "scrolled" : "paginated")
  renderer.setAttribute("max-column-count", String(cfg.maxColumnCount || 1))

  const marginPct = Math.max(2, Math.min(18, Number(cfg.marginPercent) || 6))
  if (cfg.maxColumnCount >= 2 && cfg.hingeGapPx > 0) {
    const gapPct = Math.max(marginPct, Math.ceil((cfg.hingeGapPx / Math.max(window.innerWidth, 1)) * 100) + 4)
    renderer.setAttribute("gap", `${gapPct}%`)
  } else {
    renderer.setAttribute("gap", `${marginPct}%`)
  }

  renderer.setStyles?.(buildContentCss(cfg))
}

function dispatchTapZoneFromViewportX(viewportX) {
  const width = window.innerWidth || 1
  const relX = viewportX / width
  if (relX < 0.25) {
    notifyNative("onTapZone", "LEFT")
  } else if (relX > 0.75) {
    notifyNative("onTapZone", "RIGHT")
  } else {
    notifyNative("onTapZone", "CENTER")
  }
}

function attachDocumentListeners(doc, index) {
  if (!doc || doc.__ppAttached) return
  doc.__ppAttached = true

  doc.addEventListener("click", (ev) => {
    const target = ev.target
    if (target && target.closest && target.closest("a[href]")) {
      return
    }

    // Ignore tap if user just completed a text selection drag
    const selText = doc.getSelection?.()?.toString()?.trim() || ""
    if (selText.length > 0) return

    const spanWithId = target && target.closest ? target.closest("span[id], p[id]") : null
    if (spanWithId && spanWithId.id && lastLoadedHref) {
      notifyNative("onSpanTapped", {
        href: lastLoadedHref,
        fragmentId: spanWithId.id,
        sectionIndex: index,
      })
    }

    // Convert iframe-local clientX into top-level viewport X so paginated multi-column
    // chapters (where iframe clientX can be thousands of pixels on page 2+) still map
    // accurately to LEFT / CENTER / RIGHT tap zones.
    const frameRect = doc.defaultView?.frameElement?.getBoundingClientRect?.()
    const viewportX = frameRect
      ? frameRect.left + ev.clientX
      : (typeof ev.clientX === "number" ? ev.clientX : (window.innerWidth || 1) / 2)
    dispatchTapZoneFromViewportX(viewportX)
  })

  doc.addEventListener("selectionchange", () => {
    const sel = doc.getSelection?.()
    const text = sel ? sel.toString().trim() : ""
    if (text.length > 0) {
      notifyNative("onTextSelected", {
        text,
        sectionIndex: index,
        href: lastLoadedHref || "",
      })
    }
  })
}

function clearActiveHighlight() {
  if (activeSpanEl) {
    activeSpanEl.classList.remove(ACTIVE_CLASS)
    activeSpanEl.ownerDocument?.body?.classList?.remove(DIM_ROOT_CLASS)
    activeSpanEl = null
  }
}

function flattenToc(items, depth = 0, out = []) {
  if (!Array.isArray(items)) return out
  for (const item of items) {
    out.push({
      label: item.label || "",
      href: item.href || "",
      depth,
    })
    if (item.subitems && item.subitems.length > 0) {
      flattenToc(item.subitems, depth + 1, out)
    }
  }
  return out
}

let isOpeningBook = false

async function openBook(bookUrl, initialTarget) {
  if (isOpeningBook) return
  isOpeningBook = true
  try {
    console.log(`[PagePortalReader] openBook(${bookUrl}, target=${initialTarget || "none"})`)
    const root = document.getElementById("reader-root")
    if (root && !root.__ppMarginTapAttached) {
      root.__ppMarginTapAttached = true
      root.addEventListener("click", (ev) => {
        // Iframe clicks don't bubble across iframe boundary; this catches outer margin taps.
        if (typeof ev.clientX === "number") {
          dispatchTapZoneFromViewportX(ev.clientX)
        }
      })
    }
    if (view) {
      view.close?.()
      view.remove()
      view = null
    }
    clearActiveHighlight()

    view = document.createElement("foliate-view")
    root.appendChild(view)

    view.addEventListener("load", (e) => {
      const { doc, index } = e.detail
      const section = view.book?.sections?.[index]
      if (section?.id) {
        lastLoadedHref = section.id
      }
      attachDocumentListeners(doc, index)
      console.log(`[PagePortalReader] Section loaded: index=${index}, href=${section?.id || ""}`)
    })

    view.addEventListener("relocate", (e) => {
      const detail = e.detail || {}
      const sectionIdx = detail.index ?? 0
      const section = view.book?.sections?.[sectionIdx]
      const href = section?.id || detail.tocItem?.href || lastLoadedHref || ""
      lastLoadedHref = href

      const payload = {
        href,
        cfi: detail.cfi || "",
        fraction: typeof detail.fraction === "number" ? detail.fraction : 0,
        sectionIndex: sectionIdx,
        totalSections: view.book?.sections?.length || 1,
        chapterTitle: detail.tocItem?.label || "",
        isUserInitiated: !isProgrammaticNavigation,
      }
      isProgrammaticNavigation = false
      notifyNative("onRelocate", payload)
    })

    // Prefer streaming individual EPUB entries on demand via /book/manifest.json
    if (typeof bookUrl === "string" && bookUrl.endsWith("manifest.json")) {
      const epubBook = await buildOnDemandEpubBook(bookUrl)
      await view.open(epubBook)
    } else {
      await view.open(bookUrl)
    }

    applyRendererLayout(currentConfig)

    const toc = flattenToc(view.book?.toc || [])
    const sectionCount = view.book?.sections?.length || 0
    console.log(`[PagePortalReader] Book ready: "${view.book?.metadata?.title || ""}" (${sectionCount} sections, ${toc.length} toc items)`)
    if (sectionCount === 0) {
      throw new Error("EPUB spine has no readable chapters")
    }

    notifyNative("onBookReady", {
      title: view.book?.metadata?.title || "",
      sectionCount,
      toc,
    })

    if (initialTarget && initialTarget.length > 0) {
      isProgrammaticNavigation = true
      try {
        await view.init({ lastLocation: initialTarget })
      } catch (targetErr) {
        console.warn("[PagePortalReader] initialTarget failed, falling back to text start:", targetErr)
        isProgrammaticNavigation = true
        await view.init({ showTextStart: true })
      }
    } else {
      isProgrammaticNavigation = true
      await view.init({ showTextStart: true })
    }

    // Safeguard: if landmarks/textStart resolved to nothing, explicitly navigate to section 0
    const renderedContents = view.renderer?.getContents?.() || []
    if (renderedContents.length === 0) {
      console.warn("[PagePortalReader] view.init rendered 0 sections; forcing goTo(0)")
      isProgrammaticNavigation = true
      await view.goTo(0)
    }
  } catch (err) {
    console.error("Failed to open EPUB in foliate-js:", err)
    notifyNative("onError", String(err?.message || err))
  } finally {
    isOpeningBook = false
  }
}

async function highlightSpan(href, fragmentId, autoTurnPage = true) {
  if (!view || !fragmentId) return
  try {
    const contents = view.renderer?.getContents?.() || []
    let foundEl = null
    let foundDoc = null

    for (const item of contents) {
      const doc = item.doc
      if (!doc) continue
      const candidate = doc.getElementById(fragmentId)
      if (candidate) {
        foundEl = candidate
        foundDoc = doc
        break
      }
    }

    if (!foundEl && href && autoTurnPage) {
      isProgrammaticNavigation = true
      await view.goTo(`${href}#${fragmentId}`)
      const refreshed = view.renderer?.getContents?.() || []
      for (const item of refreshed) {
        const candidate = item.doc?.getElementById(fragmentId)
        if (candidate) {
          foundEl = candidate
          foundDoc = item.doc
          break
        }
      }
    }

    if (!foundEl) return

    clearActiveHighlight()
    activeSpanEl = foundEl
    foundEl.classList.add(ACTIVE_CLASS)
    if (currentConfig.highlightStyle === "DIM" && foundDoc?.body) {
      foundDoc.body.classList.add(DIM_ROOT_CLASS)
    }

    if (autoTurnPage) {
      const rect = foundEl.getBoundingClientRect()
      const vw = window.innerWidth || 1
      const vh = window.innerHeight || 1
      const isOffscreen =
        rect.right > vw - 4 || rect.left < 0 || rect.bottom > vh - 4 || rect.top < 0
      if (isOffscreen) {
        isProgrammaticNavigation = true
        if (currentConfig.flow === "scrolled") {
          foundEl.scrollIntoView({ behavior: "smooth", block: "center" })
        } else {
          await view.goTo(foundEl)
        }
      }
    }
  } catch (err) {
    console.warn("highlightSpan error:", err)
  }
}

async function searchBook(query) {
  if (!view || !query || query.trim().length < 2) {
    notifyNative("onSearchResults", [])
    return
  }
  const results = []
  try {
    for await (const item of view.search({ query: query.trim() })) {
      if (item === "done") break
      if (item.subitems) {
        for (const sub of item.subitems) {
          results.push({
            cfi: sub.cfi || "",
            chapterTitle: item.label || "",
            excerpt: `${sub.excerpt?.pre || ""}${sub.excerpt?.match || ""}${sub.excerpt?.post || ""}`,
          })
          if (results.length >= 60) break
        }
      }
      if (results.length >= 60) break
    }
  } catch (err) {
    console.warn("searchBook error:", err)
  }
  notifyNative("onSearchResults", results)
}

window.PagePortalReader = {
  openBook,
  applyStyle(configJson) {
    try {
      const parsed = typeof configJson === "string" ? JSON.parse(configJson) : configJson
      currentConfig = { ...currentConfig, ...parsed }
      applyRendererLayout(currentConfig)
    } catch (e) {
      console.error("applyStyle failed:", e)
    }
  },
  setFoldableLayout(maxColumnCount, hingeGapPx) {
    currentConfig = {
      ...currentConfig,
      maxColumnCount: Number(maxColumnCount) || 1,
      hingeGapPx: Number(hingeGapPx) || 0,
    }
    applyRendererLayout(currentConfig)
  },
  nextPage() {
    view?.next?.()
  },
  prevPage() {
    view?.prev?.()
  },
  goTo(target) {
    if (!view || !target) return
    isProgrammaticNavigation = true
    view.goTo(target)
  },
  goToFraction(fraction) {
    if (!view) return
    isProgrammaticNavigation = true
    view.goToFraction(Math.max(0, Math.min(1, Number(fraction) || 0)))
  },
  highlightSpan,
  clearHighlight: clearActiveHighlight,
  searchBook,
}

window.__ppEngineReady = true
console.log("[PagePortalReader] Engine ready, notifying native bridge...")
notifyNative("onEngineReady")
