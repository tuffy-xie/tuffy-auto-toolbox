# Telegram 通知设置

1. 在 Telegram 的 @BotFather 创建或选择自己的机器人，取得 Token。不要把 Token 发到聊天或放进日志。
2. 在Tuffy「设置 → Telegram 通知」填写 Bot 用户名（可选）和 Token。先在 Telegram 打开该机器人并发送 /start。
3. 点「连接并识别接收人」。软件核对机器人身份，并将唯一的私聊接收 Chat ID 自动填入。若机器人已有 Webhook 或多个私聊，手动填入你自己的 Chat ID；群和频道也可手填。Bot 名称用于核对身份，不能代替接收 Chat ID。
4. 开启通知开关并点「保存」，然后点「测试推送」。手机显示「测试推送成功」且 Telegram 收到消息后，才算真实投递通过。

每天发一条文字日报：今日任务、明日预约、每日签到和设备状态。今日任务、签到和明日预约都结束后发送，预约没做完时最晚在预约开始 3.5 小时后发出；发出时还没完成的部分，完成后补发一次。「测试推送」会立刻发出当前的日报。

换机器人：先在新机器人里发 /start，再把用户名改成新机器人的（或清空），粘贴新 Token，点「保存设置」和「测试推送」。

推送使用手机网络，独立于 Windows/USB；Token经AndroidKeyStore加密保存，不导出到任务证据。

官方接口：[getMe / sendMessage](https://core.telegram.org/bots/api#sendmessage)、[getUpdates](https://core.telegram.org/bots/api#getupdates)。
