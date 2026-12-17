/**
 *
 * @constructor {OpsSecureRouter}
 * @type {OpsSecureRouter}
 */
function OpsSecureRouter() {

}

/**
 * 将 btoa 的结果（标准 Base64）转换为 URL-safe Base64
 * 规则：'+' -> '-'，'/' -> '_'，去掉末尾 '=' 填充
 * @param {string} b64 - btoa() 返回的标准 Base64 字符串
 * @returns {string} URL-safe Base64 字符串
 */
OpsSecureRouter.toUrlSafeBase64 = function (b64) {
    if (!b64) {
        return b64;
    }
    return b64
        .replace(/\+/g, '-')
        .replace(/\//g, '_')
        .replace(/=+$/, '');
}

/**
 * 逆向：URL-safe Base64 -> 标准 Base64
 * 补回 '=' 填充，'-' -> '+'，'_' -> '/'
 */
OpsSecureRouter.fromUrlSafeBase64 = function (urlSafe) {
    if (!urlSafe) {
        return urlSafe;
    }
    let b64 = urlSafe
        .replace(/-/g, '+')
        .replace(/_/g, '/');
    // 补回 padding
    const pad = b64.length % 4;
    if (pad === 2) {
        b64 += '==';
    } else if (pad === 3) {
        b64 += '=';
    } else if (pad === 1) {
        throw new Error('Invalid base64 length');
    }
    return b64;
}

OpsSecureRouter.encodeBase64Url = function (str) {
    if (!str) {
        return str;
    }
    return OpsSecureRouter.toUrlSafeBase64(btoa(str))
}

OpsSecureRouter.decodeBase64Url = function (str) {
    if (!str) {
        return str;
    }
    return atob(OpsSecureRouter.fromUrlSafeBase64(str))
}


/**
 *
 * @param str {string}
 * @param salt {string}
 * @returns {string}
 */
OpsSecureRouter.mix_encode = function (str, salt) {
    if (!str || !salt) {
        return str;
    }
    let ret = '';
    let j = 0;
    for (let i = 0; i < str.length; i++) {
        ret += salt.charAt(j);
        ret += str.charAt(i);
        j = (j + 1) % salt.length;
    }
    ret += salt.charAt(j);
    return ret;
}

/**
 *
 * @param str {string}
 * @returns {string}
 */
OpsSecureRouter.mix_decode = function (str) {
    if (!str) {
        return str;
    }
    let ret = '';
    for (let i = 1; i < str.length - 1; i += 2) {
        ret += str.charAt(i);
    }
    return ret;
}

// ---------- URL 解析 ----------
/**
 *
 * @param config {{url: string, baseURL: string}}
 * @returns {string}
 */
OpsSecureRouter.resolveFullUrl = function (config) {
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
OpsSecureRouter.opsRequestInterceptor = function (config) {
    let mixedRelativePath = config.mixedRelativePath || './';

    if (!window.location.pathname.endsWith('/')) {
        mixedRelativePath = '../' + mixedRelativePath
    }
    mixedRelativePath = mixedRelativePath.replace('//', '/')

    const baseUrlObj = new URL(OpsSecureRouter.resolveFullUrl({
        url: mixedRelativePath,
        baseURL: window.location.href
    }))

    if (baseUrlObj.origin != window.location.origin) {
        return config;
    }
    const basePathName = decodeURIComponent(baseUrlObj.pathname);

    const urlObj = new URL(OpsSecureRouter.resolveFullUrl({
        url: config.url,
        baseURL: config.href,
    }));
    const decodedPathname = decodeURIComponent(urlObj.pathname);

    const realPath = decodedPathname.substring(basePathName.length - 1);    // 如 /app/list

    let text = Math.random().toString(16).substring(2);
    let encodeRealPath = OpsSecureRouter.encodeBase64Url(OpsSecureRouter.mix_encode(realPath, text))
    urlObj.pathname = `${basePathName}/api/${encodeRealPath}`; // search/hash 自动保留
    urlObj.pathname = urlObj.pathname.replace("//", '/')
    config.url = urlObj.href;

    return config;
}
