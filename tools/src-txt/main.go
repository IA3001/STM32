package main

import (
	"fmt"
	"os"
	"os/exec"
	"path/filepath"
	"strings"
)

func findTool(names ...string) string {
	for _, n := range names {
		if p, err := exec.LookPath(n); err == nil {
			return p
		}
	}
	return ""
}

func pandocPath() string {
	if p := findTool("pandoc.exe", "pandoc"); p != "" {
		return p
	}
	cands := []string{}
	if la := os.Getenv("LOCALAPPDATA"); la != "" {
		cands = append(cands, filepath.Join(la, "Pandoc", "pandoc.exe"), filepath.Join(la, "Pandoc", "pandoc"))
	}
	if pf := os.Getenv("ProgramFiles"); pf != "" {
		cands = append(cands, filepath.Join(pf, "Pandoc", "pandoc.exe"))
	}
	if exe, err := os.Executable(); err == nil {
		cands = append(cands, filepath.Join(filepath.Dir(exe), "pandoc.exe"))
	}
	for _, c := range cands {
		if st, err := os.Stat(c); err == nil && !st.IsDir() {
			return c
		}
	}
	return ""
}

func convert(in, outDir string) error {
	absIn, err := filepath.Abs(in)
	if err != nil {
		return err
	}
	st, err := os.Stat(absIn)
	if err != nil {
		return fmt.Errorf("找不到输入文件: %s", in)
	}
	if st.IsDir() {
		return fmt.Errorf("输入是目录，跳过: %s", in)
	}
	ext := strings.ToLower(filepath.Ext(absIn))
	if ext == ".txt" {
		return fmt.Errorf("输入已经是 txt，跳过: %s", in)
	}
	base := strings.TrimSuffix(filepath.Base(absIn), filepath.Ext(absIn))
	out := filepath.Join(outDir, base+".txt")

	var cmd *exec.Cmd
	if ext == ".pdf" {
		if pdftotext := findTool("pdftotext.exe", "pdftotext"); pdftotext != "" {
			// pdftotext 后面直接跟输入和输出两个参数
			cmd = exec.Command(pdftotext, "-enc", "UTF-8", "-layout", absIn, out)
		}
	}
	if cmd == nil {
		pandoc := pandocPath()
		if pandoc == "" {
			return fmt.Errorf("未找到 pandoc，请确认已安装并加入 PATH")
		}
		cmd = exec.Command(pandoc, absIn, "-t", "plain", "--wrap=none", "-o", out)
	}
	cmd.Stdout = os.Stdout
	cmd.Stderr = os.Stderr
	if err := cmd.Run(); err != nil {
		return fmt.Errorf("转换失败 (%s): %v", filepath.Base(absIn), err)
	}
	fmt.Printf("OK  %s  ->  %s\n", filepath.Base(absIn), out)
	return nil
}

func pause() {
	if st, err := os.Stdin.Stat(); err == nil && (st.Mode()&os.ModeCharDevice) != 0 {
		fmt.Print("\n按回车退出...")
		fmt.Scanln()
	}
}

func main() {
	args := os.Args[1:]
	if len(args) == 0 || args[0] == "-h" || args[0] == "--help" || args[0] == "/?" {
		fmt.Println("用法: doc2txt.exe <文件1> [文件2 ...]")
		fmt.Println("  把输入文件转成同名 .txt，输出到本 exe 所在目录。")
		fmt.Println("  支持拖拽文件到 exe 上，或从命令行传路径。")
		if len(args) > 0 {
			pause()
		}
		os.Exit(0)
	}

	exe, err := os.Executable()
	if err != nil {
		fmt.Fprintln(os.Stderr, "无法确定程序目录:", err)
		os.Exit(1)
	}
	outDir := filepath.Dir(exe)

	failed := 0
	for _, in := range args {
		if err := convert(in, outDir); err != nil {
			fmt.Fprintln(os.Stderr, "ERR", err)
			failed++
		}
	}
	if len(args) > 1 {
		fmt.Printf("\n完成: %d 个成功, %d 个失败\n", len(args)-failed, failed)
	}
	pause()
	if failed > 0 {
		os.Exit(1)
	}
}
