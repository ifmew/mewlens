package cn.fieldlens.mobile;

/** Produced only on a copy action. Do not show a live invite in the help text. */
final class AgentConnection {
    static String prompt(String relay,String invite){
        if(invite==null || !invite.matches("tc[-_a-zA-Z0-9]{16,8190}") ||
           relay==null || !relay.matches("[a-zA-Z0-9.-]{0,253}"))throw new IllegalArgumentException();
        return "请直接连接我的小爪机并继续任务。使用本机 xiaozhuaji-mcp.exe 0.16.4 或更高版本，"
            +"以 stdio 启动，参数 -capture，服务名 fieldlens。已配置就复用，重启会自动恢复配对。\n"
            +"首次调用 devices，参数如下\n{\"connection\":\"FL1:"+relay+":"+invite+"\"}\n"
            +"成功后用 devices({}) 查询状态，刷新 tools/list，设备 ID 为 phone。无需扫码或手机确认。"
            +"断网或手机重开 MCP 后等待自动重连。连接已移除时停止重试。EXE 重启后直接使用 devices({})，勿重发结果不明的动作。"
            +"操作键鼠前先拍照确认窗口、焦点和输入法。不回显、记录或转发连接信息，不把它写进命令行或配置文件。";
    }
    private AgentConnection(){}
}
