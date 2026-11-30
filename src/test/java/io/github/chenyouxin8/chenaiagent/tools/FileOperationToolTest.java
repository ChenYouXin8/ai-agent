package io.github.chenyouxin8.chenaiagent.tools;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

public class FileOperationToolTest {

    @Test
    public void testReadFile() {
        FileOperationTool tool = new FileOperationTool();
        String fileName = "编程导航.txt";
        String result = tool.readFile(fileName);
        assertNotNull(result);
    }

    @Test
    public void testWriteFile() {
        FileOperationTool tool = new FileOperationTool();
        String fileName = "编程导航.txt";
        String content = "https://www.codefather.cn 程序员编程学习交流社区";
        String result = tool.writeFile(fileName, content);
        assertNotNull(result);
    }

    @Test
    public void traversalOutsideDataDirIsRejected() {
        FileOperationTool tool = new FileOperationTool();
        // 读：曾经可以读到项目根目录的 .env（模型密钥）
        assertTrue(tool.readFile("../../.env").startsWith("Error:"), "读取穿越未被拦截");
        assertTrue(tool.readFile("../../../etc/passwd").startsWith("Error:"), "深度穿越未被拦截");
        // 写：曾经可以覆盖启动脚本
        assertTrue(tool.writeFile("../../pwn.txt", "x").startsWith("Error:"), "写入穿越未被拦截");
    }
}
