package com.laptopstore.laptopstore.Controller;

import com.laptopstore.laptopstore.assistant.AssistantService;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.stereotype.Controller;
import org.springframework.ui.Model;
import org.springframework.web.bind.annotation.GetMapping;

/** [DEMO-5B] Trang trò chuyện với trợ lý kinh doanh. Chỉ ADMIN. */
@Controller
@PreAuthorize("hasRole('ADMIN')")
public class AdminAssistantController {

    private final AssistantService assistant;

    public AdminAssistantController(AssistantService assistant) {
        this.assistant = assistant;
    }

    @GetMapping("/admin/assistant")
    public String page(Model model) {
        model.addAttribute("pageTitle", "Trợ lý AI kinh doanh - LaptopStore Admin");
        model.addAttribute("aiStatus", assistant.aiStatus());
        model.addAttribute("starters", assistant.starters());
        model.addAttribute("maxQuestion", AssistantService.MAX_QUESTION);
        return "admin/assistant";
    }
}
