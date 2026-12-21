package com.coffeeshop.service;

import com.coffeeshop.config.CoffeeShopProperties;
import com.coffeeshop.domain.Menu;
import com.coffeeshop.repository.MenuRepository;
import org.springframework.stereotype.Service;

@Service
public class MenuService {

    private final MenuRepository menuRepository;
    private final CoffeeShopProperties properties;

    public MenuService(MenuRepository menuRepository, CoffeeShopProperties properties) {
        this.menuRepository = menuRepository;
        this.properties = properties;
    }

    public Menu getMenu() {
        return new Menu(
                properties.getCurrency(),
                menuRepository.findCategories(),
                menuRepository.findSellableItems(),
                menuRepository.findActiveOffers());
    }
}
