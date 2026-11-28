package com.jcurl.model;

/**
 * 变量 — 用于环境变量、集合变量、全局变量。
 * <p>
 * 与 KeyValue 的区别: 增加 {@code secret} 标记。
 * <p>
 * 注意: {@code secret} 仅是<b>界面掩码显示</b>标记 (UI 在隐藏敏感值模式下把 Value 显示为
 * {@code ******}), 并<b>不对</b> value 做任何加密或编码 —— value 在
 * {@code .api-client/environments/*.json}、{@code globals.json}、{@code collections/*.json}
 * 中均以<b>明文</b>持久化。需要真正的机密保护应在部署层 (文件系统权限/磁盘加密) 处理,
 * 不在此模型层。
 */
public class Variable {

    private String key;
    private String value;
    private String description;
    private boolean enabled = true;
    /** 是否为敏感变量 (Secret): 仅控制界面掩码显示, 不影响存储 */
    private boolean secret = false;

    public Variable() {
    }

    public Variable(String key, String value) {
        this.key = key;
        this.value = value;
    }

    public Variable(String key, String value, boolean enabled) {
        this.key = key;
        this.value = value;
        this.enabled = enabled;
    }

    public String getKey() {
        return key;
    }

    public void setKey(String key) {
        this.key = key;
    }

    public String getValue() {
        return value;
    }

    public void setValue(String value) {
        this.value = value;
    }

    public String getDescription() {
        return description;
    }

    public void setDescription(String description) {
        this.description = description;
    }

    public boolean isEnabled() {
        return enabled;
    }

    public void setEnabled(boolean enabled) {
        this.enabled = enabled;
    }

    public boolean isSecret() {
        return secret;
    }

    public void setSecret(boolean secret) {
        this.secret = secret;
    }
}
