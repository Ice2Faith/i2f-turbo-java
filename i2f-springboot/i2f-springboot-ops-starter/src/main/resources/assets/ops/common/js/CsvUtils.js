/**
 * @constructor {CsvUtils}
 * @type {CsvUtils}
 */
function CsvUtils() {

}

CsvUtils.formatDate = function (date) {
    const d = new Date(date);
    if (isNaN(d.getTime())) {
        return date;
    }

    const pad = (n) => String(n).padStart(2, "0");
    return `${d.getFullYear()}-${pad(d.getMonth() + 1)}-${pad(d.getDate())} ${pad(d.getHours())}:${pad(d.getMinutes())}:${pad(d.getSeconds())}`;
}

CsvUtils.escapeCsv = function (value) {
    if (value === null || value === undefined) {
        return "";
    }

    if (value instanceof Date) {
        return '"' + CsvUtils.formatDate(value) + '"';
    }

    if (typeof value === "bigint") {
        return '"' + String(value) + '"';
    }

    if (typeof value === "number") {
        if (!Number.isSafeInteger(value)) {
            return '"' + String(value) + '"';
        }
    }

    const str = String(value);

    // 如果包含逗号、双引号、换行符，就需要用双引号包起来
    if (str.includes(",") || str.includes('"') || str.includes("\n") || str.includes("\r")) {
        return '"' + str.replace(/"/g, '""') + '"';
    }

    return str;
}

CsvUtils.hasValue = function (val) {
    return val !== undefined && val !== null;
}

/**
 *
 * @param obj {any}
 * @param headList { [{prop:string,label: string|null|undefined}] }
 * @returns {string}
 */
CsvUtils.objectToCsv = function (obj, headList) {
    if (CsvUtils.hasValue(obj)
        && !Array.isArray(obj)) {
        if (Object.keys(obj).length == 0) {
            if (typeof obj === 'object') {
                if (obj instanceof Date) {
                    obj = {
                        obj: CsvUtils.formatDate(obj)
                    };
                    headList = null;
                } else {
                    obj = {
                        obj: JSON.stringify(obj)
                    };
                    headList = null;
                }
            } else {
                obj = {
                    obj: obj
                };
                headList = null;
            }
        }
    }
    if (CsvUtils.hasValue(obj)
        && !Array.isArray(obj)) {
        obj = [obj]
    }
    if (!Array.isArray(obj)
        || obj.length === 0) {
        return "";
    }

    // 从第一个元素获取所有 property 作为列名
    let headers = Object.keys(obj[0]).map(e => {
        return {
            label: e,
            prop: e,
        }
    });
    if (headList && headList.length > 0) {
        headers = headList.map(e => {
            if (typeof e === 'string') {
                return {
                    label: e,
                    prop: e
                }
            } else {
                return {
                    label: e.label || e.prop,
                    prop: e.prop,
                }
            }
        })
    }

    const rows = [
        headers.map(e => CsvUtils.escapeCsv(e.label)).join(","),
        ...obj.map(item =>
            headers.map(e => CsvUtils.escapeCsv(item[e.prop])).join(",")
        )
    ];

    return rows.join("\n");
}

/**
 *
 * @param obj {any}
 * @param fileName {string}
 * @param headList { [{prop:string,label: string|null|undefined}] }
 */
CsvUtils.downloadCsv = function (obj, fileName = "data.csv", headList) {
    const csv = CsvUtils.objectToCsv(obj, headList);
    if (!csv) {
        return;
    }

    // 如果包含中文，建议加 BOM，避免 Excel 打开乱码
    const BOM = "\uFEFF";
    const blob = new Blob([BOM + csv], {type: "text/csv;charset=utf-8;"});
    const url = URL.createObjectURL(blob);

    const a = document.createElement("a");
    a.href = url;
    a.download = fileName;
    document.body.appendChild(a);
    a.click();
    document.body.removeChild(a);
    URL.revokeObjectURL(url);
}