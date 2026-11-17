import os


def connection_details(error):
    """仅输出异常类型和网络错误码，不输出请求头、密钥或代理凭据。"""
    chain = []
    seen = set()
    current = error
    while current is not None and id(current) not in seen:
        seen.add(id(current))
        item = type(current).__name__
        for name in ("errno", "winerror", "verify_code"):
            value = getattr(current, name, None)
            if isinstance(value, int):
                item += f" {name}={value}"
        chain.append(item)
        current = current.__cause__ or current.__context__
    proxy_names = [name for name in (
        "HTTP_PROXY", "HTTPS_PROXY", "ALL_PROXY", "http_proxy", "https_proxy", "all_proxy"
    ) if os.environ.get(name)]
    bypass = bool(os.environ.get("NO_PROXY") or os.environ.get("no_proxy"))
    return " -> ".join(chain) + f"; proxy_env={','.join(proxy_names) or 'none'}; no_proxy_set={bypass}"
