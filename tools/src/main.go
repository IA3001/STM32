package main

import (
	"fmt"
	"os"
	"os/exec"
	"path/filepath"
	"strings"
)

func pandocPath() string {
	if p, err := exec.LookPath("pandoc.exe"); err == nil {
		return p
	}
	if p, err := exec.LookPath("pandoc"); err == nil {
		return p
	}
	candidates := []string{}
	if la := os.Getenv("LOCALAPPDATA"); la != "" {
		candidates = append(candidates, filepath.Join(la, "Pandoc", "pandoc.exe"),
			filepath.Join(la, "Pandoc", "pandoc"))
	}
	if pf := os.Getenv("ProgramFiles"); pf != "" {
		candidates = append(candidates, filepath.Join(pf, "Pandoc", "pandoc.exe"))
	}
	if exe, err := os.Executable(); err == nil {
		candidates = append(candidates, filepath.Join(filepath.Dir(exe), "pandoc.exe"))
	}
	for _, c := range candidates {
		if st, err := os.Stat(c); err == nil && !st.IsDir() {
			return c
		}
	}
	return ""
}

func convert(pandoc, in, outDir string) error {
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
	if ext == ".md" || ext == ".markdown" {
		return fmt.Errorf("输入已经是 Markdown，跳过: %s", in)
	}
	base := strings.TrimSuffix(filepath.Base(absIn), filepath.Ext(absIn))
	out := filepath.Join(outDir, base+".md")

	mediaDir := filepath.Join(outDir, base+"_media")
	args := []string{absIn, "-t", "gfm", "--wrap=none", "--extract-media=" + mediaDir, "-o", out}
	cmd := exec.Command(pandoc, args...)
	cmd.Stdout = os.Stdout
	cmd.Stderr = os.Stderr
	if err := cmd.Run(); err != nil {
		return fmt.Errorf("pandoc 转换失败 (%s): %v", filepath.Base(absIn), err)
	}
	// 把图片的绝对路径改成相对 md 文件的路径，方便整个目录拷走
	if b, err := os.ReadFile(out); err == nil {
		s := string(b)
		rel := base + "_media/"
		s = strings.ReplaceAll(s, mediaDir+string(os.PathSeparator), rel)
		s = strings.ReplaceAll(s, mediaDir+"/", rel)
		s = strings.ReplaceAll(s, filepath.ToSlash(mediaDir)+"/", rel)
		_ = os.WriteFile(out, []byte(s), 0644)
	}
	fmt.Printf("OK  %s  ->  %s\n", filepath.Base(absIn), out)
	return nil
}

func pause() {
	// 双击运行时保留窗口输出；管道/重定向时跳过
	if st, err := os.Stdin.Stat(); err == nil && (st.Mode()&os.ModeCharDevice) != 0 {
		fmt.Print("\n按回车退出...")
		fmt.Scanln()
	}
}

func main() {
	args := os.Args[1:]
	if len(args) == 0 || args[0] == "-h" || args[0] == "--help" || args[0] == "/?" {
		fmt.Println("用法: doc2md.exe <文件1> [文件2 ...]")
		fmt.Println("  把输入文件用 pandoc 转成同名 .md，输出到本 exe 所在目录。")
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

	pandoc := pandocPath()
	if pandoc == "" {
		fmt.Fprintln(os.Stderr, "未找到 pandoc，请确认已安装并加入 PATH（或放在本 exe 同目录）。")
		pause()
		os.Exit(1)
	}

	failed := 0
	for _, in := range args {
		if err := convert(pandoc, in, outDir); err != nil {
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
