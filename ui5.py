import io

p = 'lib/features/mcp/presentation/pages/mcp_guide_page.dart'
s = io.open(p, encoding='utf-8').read()

# 在 jsx_diagnose 之前插入两个新工具条目
anchor = "    ('jsx_diagnose', '「为什么没注入」诊断'),"
add = ("    ('jsx_mcp_config', '生成可粘贴的 MCP 客户端配置'),\n"
       "    ('jsx_tunnel', '内网穿透：状态/模板/保存/启停'),\n"
       + anchor)
assert anchor in s
s = s.replace(anchor, add)

io.open(p, 'w', encoding='utf-8', newline='').write(s)
print('tools listed:', s.count("('jsx_"))
