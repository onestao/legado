# 免费联网搜索（开发验证）

面向 AI 聊天和阅读页主动提问，不是 AI 朗读角色识别、自动配音或自动章节总结的依赖。默认关闭。只向选中的引擎发送公开关键词，不自动发送书籍正文、完整历史或凭据；搜索结果为外部不可信信息。保留原有 Tavily Key 搜索和自定义 MCP 配置。

在 AI 设置的联网工具中启用免费搜索，选择一个引擎或自动池。自动模式最多尝试三个启用且未冷却的引擎；手动选择不回退。无匿名额度时不支付、不登录、不接入付费引擎。单引擎测试使用固定公开词句，显示来源数量或错误类别，并非简单的连接探测。

| 引擎 | 方式 | 开发阶段云端探测（非 Android 验收） |
| --- | --- | --- |
| Parallel、AnySearch、Keenable | 官方匿名 MCP/REST | 返回有效来源；默认自动池 |
| DDG HTML、DDG Lite、Bing | 公共 HTML | 返回有效来源，实验性 |
| Firecrawl | 匿名 REST | 返回有效来源，实验性 |
| 今日头条 | 公共页面内嵌结果 JSON | 找到公开文章和标题，实验性 |
| You.com、Exa | 官方匿名 MCP | 测试出口拒绝 HTTP 403 |
| Tavily keyless | 官方匿名 MCP | HTTP 200 但工具返回匿名限流错误 |
| 百度、360、搜狗、微信 | 公共 HTML | 重定向或空内容；未经有效结果验收，实验性 |
| SearXNG、Degoog | 自定义已授权实例 JSON | 需实例及 JSON 支持，未实测 |

Antigravity CLI 是桌面应用，不集成到 Android。所有候选引擎均需要在有权限的 Android 测试构建中复验。免费配额、网络可达性与网页结构可能变化；不处理验证码、不绕过访问控制。

官方协议参考：
- [Parallel MCP](https://parallel.ai/mcp)、[You.com MCP](https://you.com/docs/agents/mcp-server)、[Exa MCP](https://exa.ai/mcp)、[Keenable MCP](https://keenable.ai/mcp)
- [AnySearch API](https://www.anysearch.com/docs/api-endpoints/v1-search)、[Tavily keyless MCP](https://docs.tavily.com/documentation/mcp)、[Firecrawl Search](https://docs.firecrawl.dev/api-reference/endpoint/search)
- [SearXNG Search API](https://docs.searxng.org/dev/search_api.html)、[Degoog API](https://degoog-org.github.io/docs/api.html)
