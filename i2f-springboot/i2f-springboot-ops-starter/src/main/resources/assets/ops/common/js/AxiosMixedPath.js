/**
 *
 * @constructor {AxiosMixedPath}
 * @type {AxiosMixedPath}
 */
function AxiosMixedPath() {

}

// ---------- Hex（UTF-8 安全） ----------
AxiosMixedPath.encodeHex = function (str) {
    const bytes = new TextEncoder().encode(str);
    let hex = '';
    for (const b of bytes) {
        hex += b.toString(16).padStart(2, '0');
    }
    return hex;
}

// ---------- URL 解析 ----------
/**
 *
 * @param config {{url: string, baseURL: string}}
 * @returns {string}
 */
AxiosMixedPath.resolveFullUrl = function (config) {
    const {url = '', baseURL} = config;
    if (/^[a-z][a-z\d+\-.]*:\/\//i.test(url)) {
        return url;
    }

    const base = new URL(baseURL || './', window.location.href);
    if (!base.pathname.endsWith('/')) {
        base.pathname += '/';
    }

    const rel = url.replace(/^\/+/, '');
    return new URL(rel, base).href;
}

// ---------- 核心拦截器 ----------
/**
 *
 * @param config { {mixedRelativePath:string, url: string, baseURL: string}}
 * @returns {*}
 */
AxiosMixedPath.opsRequestInterceptor = function (config) {
    let mixedRelativePath = config.mixedRelativePath || './';

    if (!window.location.pathname.endsWith('/')) {
        mixedRelativePath = '../' + mixedRelativePath
    }
    mixedRelativePath = mixedRelativePath.replace('//', '/')

    const baseUrlObj = new URL(AxiosMixedPath.resolveFullUrl({
        url: mixedRelativePath,
        baseURL: window.location.href
    }))

    if (baseUrlObj.origin != window.location.origin) {
        return config;
    }
    const basePathName = decodeURIComponent(baseUrlObj.pathname);

    const urlObj = new URL(AxiosMixedPath.resolveFullUrl({
        url: config.url,
        baseURL: config.href,
    }));
    const decodedPathname = decodeURIComponent(urlObj.pathname);

    const realPath = decodedPathname.substring(basePathName.length - 1);    // 如 /app/list

    let text = Math.random().toString(16).substring(2);
    let encodeRealPath = AxiosMixedPath.encodeHex(text.substring(0, text.length / 2) + ':' + realPath + ':' + text.substring(text.length / 2))
    urlObj.pathname = `${basePathName}/api/${encodeRealPath}`; // search/hash 自动保留
    urlObj.pathname = urlObj.pathname.replace("//", '/')
    config.url = urlObj.href;

    return config;
}